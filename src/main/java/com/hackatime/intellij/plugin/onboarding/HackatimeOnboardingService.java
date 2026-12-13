package com.hackatime.intellij.plugin.onboarding;

import com.google.gson.JsonObject;
import com.hackatime.intellij.plugin.ConfigFile;
import com.hackatime.intellij.plugin.Hackatime;
import com.hackatime.intellij.plugin.HackatimeTodayStats;
import com.intellij.ide.BrowserUtil;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.text.StringUtil;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class HackatimeOnboardingService {
    private static final String CALLBACK_HOST = "127.0.0.1";
    private static final String CALLBACK_PATH = "/callback";
    private static final String DIALOG_TITLE = "Hackatime";
    private static final String HEARTBEATS_ENDPOINT =
            "https://hackatime.hackclub.com/api/hackatime/v1/users/current/heartbeats";
    private static final AtomicBoolean STARTUP_ATTEMPTED = new AtomicBoolean(false);
    private static final String CANCELLED = "Hackatime login was cancelled.";
    private static HttpServer activeServer = null;
    /** Cancels the login that is currently waiting for its callback (if any), so a new one can start cleanly. */
    private static Runnable cancelActiveLogin = null;
    private static Runnable postAuthCallback = null;

    /** Where the Hackatime login page is shown. */
    public enum LoginMode {
        /** The user's default browser. One click if they're already signed in to Hackatime there. */
        SYSTEM_BROWSER,
        /** A browser window inside the IDE with cleared cookies: always shows the login page (switch accounts). */
        EMBEDDED_FRESH
    }

    /** Thrown when the user closes the login window; never shown as an error. */
    private static final class LoginCancelledException extends RuntimeException {
        LoginCancelledException() {
            super(CANCELLED);
        }
    }

    /** Outcome of checking an API key against the Hackatime server. */
    enum KeyStatus {
        /** Server accepted the key. */
        VALID,
        /** Server rejected the key (HTTP 401) - the user needs to log in again. */
        INVALID,
        /** Account is locked / pending deletion (HTTP 403). Logging in again won't help. */
        ACCOUNT_LOCKED,
        /** Couldn't reach Hackatime (offline, DNS, timeout, 5xx). Says nothing about the key. */
        UNREACHABLE
    }

    private final Project project;
    private final HackatimeOAuthClient oauthClient;
    private final HackatimeConfigWriter configWriter;
    /**
     * Modality for this flow's UI. When login is started from a modal dialog (Settings), our dialogs must be
     * allowed to appear on top of it; with the default modality they'd wait until Settings is closed.
     */
    private ModalityState modality = ModalityState.defaultModalityState();

    public HackatimeOnboardingService(Project project) {
        this.project = project;
        this.oauthClient = new HackatimeOAuthClient();
        this.configWriter = new HackatimeConfigWriter();
    }

    private void invokeLaterUi(Runnable runnable) {
        ApplicationManager.getApplication().invokeLater(runnable, modality);
    }

    private void promptForOnboarding(String promptMessage) {
        invokeLaterUi(() -> {
            if (project.isDisposed()) {
                return;
            }
            int choice = Messages.showYesNoDialog(project, promptMessage, "Hackatime Setup", "Yes, proceed!", "No.",
                    Messages.getQuestionIcon());
            if (choice == Messages.YES) {
                runLoginInBackground(LoginMode.SYSTEM_BROWSER);
            }
        });
    }

    private void runLoginInBackground(LoginMode mode) {
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                launchBrowserLogin(mode);
            } catch (LoginCancelledException e) {
                Hackatime.log.info(CANCELLED);
            } catch (Exception e) {
                dumpDiagnostic("LOGIN", "Hackatime login failed", e);
                showError("Hackatime setup failed: " + e.getMessage());
            }
        });
    }

    public void start() {
        if (!STARTUP_ATTEMPTED.compareAndSet(false, true)) {
            return;
        }
        if (configWriter.isConfigured()) {
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                KeyStatus status = verifyCredentialsWithServer(ConfigFile.getApiKey());
                switch (status) {
                    case VALID:
                        announceConnected(null, false);
                        break;
                    case INVALID:
                        Hackatime.log.warn("Existing Hackatime API key was rejected by the server.");
                        promptForOnboarding(
                                "Your existing Hackatime configuration is invalid or expired.\n\nWould you like to reconnect now?");
                        break;
                    case ACCOUNT_LOCKED:
                        showError(accountLockedMessage());
                        break;
                    case UNREACHABLE:
                        // Probably offline. Don't nag the user to re-login; wakatime-cli queues heartbeats offline.
                        Hackatime.log.info("Couldn't reach Hackatime to verify the API key; will keep tracking.");
                        break;
                }
            });
            return;
        }
        promptForOnboarding("Hackatime is not configured yet.\n\nWould you like to connect now?");
    }

    // open the login page (system browser or embedded window) and handle the loopback callback
    private void launchBrowserLogin(LoginMode mode) throws IOException, InterruptedException {
        String state = oauthClient.newState();
        String codeVerifier = oauthClient.newCodeVerifier();
        String codeChallenge = oauthClient.codeChallenge(codeVerifier);

        AtomicReference<String> authCodeRef = new AtomicReference<>();
        AtomicReference<String> errorRef = new AtomicReference<>();
        CountDownLatch callbackLatch = new CountDownLatch(1);

        HttpServer server = HttpServer.create(new InetSocketAddress(CALLBACK_HOST, 0), 0);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Runnable cancelThisLogin = () -> {
            cancelled.set(true);
            callbackLatch.countDown();
        };
        synchronized (HackatimeOnboardingService.class) {
            activeServer = server;
            cancelActiveLogin = cancelThisLogin;
        }
        int ephemeralPort = server.getAddress().getPort();
        String dynamicRedirectUri = "http://" + CALLBACK_HOST + ":" + ephemeralPort + CALLBACK_PATH;

        // CSRF: the expected 'state' is captured here and checked inside the handler
        server.createContext(CALLBACK_PATH,
                exchange -> handleCallback(exchange, authCodeRef, state, errorRef, callbackLatch));
        server.setExecutor(null);
        server.start();

        try {
            URI authorizeUri = oauthClient.buildAuthorizeUri(dynamicRedirectUri, state, codeChallenge);
            dumpDiagnostic("OAUTH_URL", "Opening Hackatime login (" + mode + "): " + authorizeUri, null);

            AtomicReference<HackatimeEmbeddedLoginDialog> dialogRef = new AtomicReference<>();
            if (mode == LoginMode.EMBEDDED_FRESH && JcefSupport.isSupported()) {
                invokeLaterUi(() -> {
                    HackatimeEmbeddedLoginDialog dialog;
                    try {
                        dialog = new HackatimeEmbeddedLoginDialog(project, authorizeUri);
                    } catch (LinkageError e) {
                        // The IDE's built-in browser (JCEF plugin, 2026.2+) isn't usable: log in with the system browser.
                        Hackatime.log.warn("Embedded Hackatime login unavailable (" + e + "); using the system browser.");
                        openSystemBrowserInstead(authorizeUri);
                        return;
                    }
                    dialogRef.set(dialog);
                    dialog.show(); // modal: returns when the dialog closes
                    // Closed by the user before Hackatime called back -> cancel (unless they switched browsers).
                    if (callbackLatch.getCount() > 0 && !dialog.switchedToSystemBrowser()) {
                        cancelThisLogin.run();
                    }
                });
            } else {
                if (mode == LoginMode.EMBEDDED_FRESH) {
                    Hackatime.log.info("The IDE's built-in browser (JCEF) isn't available; using the system browser.");
                    openSystemBrowserInstead(authorizeUri);
                } else {
                    BrowserUtil.browse(authorizeUri);
                }
            }

            boolean callbackReceived = callbackLatch.await(5, TimeUnit.MINUTES);
            // The callback arrived (or we gave up): close the embedded window if it's still open. This also covers
            // email logins, where the link is opened in the system browser and the callback comes from there.
            // ModalityState.any(): the login window is modal, so a task queued with the caller's modality would only
            // run after that very window was closed by hand.
            ApplicationManager.getApplication().invokeLater(() -> {
                HackatimeEmbeddedLoginDialog dialog = dialogRef.get();
                if (dialog != null && !dialog.isDisposed()) {
                    dialog.close(HackatimeEmbeddedLoginDialog.OK_EXIT_CODE);
                }
            }, ModalityState.any());
            if (cancelled.get()) {
                throw new LoginCancelledException();
            }
            if (!callbackReceived) {
                throw new IllegalStateException("Timed out waiting for Hackatime authorization.");
            }
            if (errorRef.get() != null && !errorRef.get().isBlank()) {
                throw new IllegalStateException(errorRef.get());
            }
            String returnedCode = authCodeRef.get();
            if (returnedCode == null || returnedCode.isBlank()) {
                throw new IllegalStateException("Hackatime did not return an authorization code.");
            }

            String accessToken = oauthClient.exchangeCodeForToken(returnedCode, codeVerifier, dynamicRedirectUri);
            String accountLabel = fetchAccountLabel(accessToken);
            String apiKey = oauthClient.fetchApiKey(accessToken);

            KeyStatus status = verifyCredentialsWithServer(apiKey);
            if (status == KeyStatus.ACCOUNT_LOCKED) {
                throw new IllegalStateException(accountLockedMessage());
            }
            if (status != KeyStatus.VALID) {
                throw new IllegalStateException("Hackatime servers rejected the new API key.");
            }

            // Writes ~/.wakatime.cfg and refreshes the cached key, so the very next heartbeat uses the new key.
            // (Heartbeat sending itself is gated by wakatime-cli being installed - see Hackatime.READY.)
            configWriter.write(apiKey);

            HackatimeUiStateService uiState = HackatimeUiStateService.getInstance();
            if (uiState != null) {
                uiState.setConnectedAs(accountLabel);
            }
            // New account/key: drop the old numbers and show this account's time right away.
            HackatimeTodayStats.reset();
            showSuccess(accountLabel);
        } finally {
            server.stop(0);
            synchronized (HackatimeOnboardingService.class) {
                if (cancelActiveLogin == cancelThisLogin) {
                    cancelActiveLogin = null;
                }
                if (activeServer == server) {
                    activeServer = null;
                }
            }
        }
    }

    /** Best effort: a failure here must never fail the whole login. */
    private String fetchAccountLabel(String accessToken) {
        try {
            JsonObject profile = oauthClient.fetchProfile(accessToken);
            return HackatimeOAuthClient.profileDisplayName(profile);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            Hackatime.log.warn("Couldn't fetch Hackatime profile (login continues): " + e.getMessage());
            return null;
        }
    }

    /**
     * Start Hackatime Login now (Settings button, "Log In / Switch Account" action), even if already configured.
     * Shows the login page in a fresh in-IDE browser window, so the user can choose any account; falls back to
     * the system browser where the embedded browser isn't available. Call on the EDT.
     *
     * @param onComplete run on the UI thread after a successful login (may be null)
     */
    public void forceStart(Runnable onComplete) {
        forceStart(onComplete, LoginMode.EMBEDDED_FRESH);
    }

    public void forceStart(Runnable onComplete, LoginMode mode) {
        postAuthCallback = onComplete;
        // Remember the caller's modality (e.g. the Settings dialog) so our dialogs can show on top of it.
        if (ApplicationManager.getApplication().isDispatchThread()) {
            modality = ModalityState.current();
        }

        synchronized (HackatimeOnboardingService.class) {
            if (cancelActiveLogin != null) {
                cancelActiveLogin.run(); // the previous attempt ends quietly instead of timing out later
                cancelActiveLogin = null;
            }
            if (activeServer != null) {
                try {
                    activeServer.stop(0); // kills the existing callback listener from an earlier attempt
                    Hackatime.log.info("Stopped a previous Hackatime login callback server.");
                } catch (Exception e) {
                    // already stopped - nothing to do
                }
                activeServer = null;
            }
        }
        runLoginInBackground(mode);
    }

    // CSRF-safe callback handler: a wrong 'state' never renders the success page
    private void handleCallback(
            HttpExchange exchange,
            AtomicReference<String> authCodeRef,
            String originalState,
            AtomicReference<String> errorRef,
            CountDownLatch callbackLatch) throws IOException {

        Map<String, String> params = parseQuery(exchange.getRequestURI().getRawQuery());
        String code = params.get("code");
        String returnedState = params.get("state");
        String error = params.get("error");
        String errorDescription = params.get("error_description");

        String response;
        if (error != null && !error.isBlank()) {
            String message = (errorDescription != null && !errorDescription.isBlank()) ? errorDescription : error;
            errorRef.set(message);
            response = getFailureHtmlPage("Authorization Failed", message);
        } else if (code == null || code.isBlank()) {
            errorRef.set("Hackatime did not return an authorization code.");
            response = getFailureHtmlPage("Authorization Failed", "No authorization code returned.");
        } else if (!originalState.equals(returnedState)) {
            errorRef.set("Invalid state returned. Request intercepted.");
            response = getFailureHtmlPage("Security Error", "Invalid State token. Request intercepted.");
        } else {
            authCodeRef.set(code);
            response = getSuccessHtmlPage();
        }

        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }

        callbackLatch.countDown();
    }

    private Map<String, String> parseQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return Map.of();
        }
        return java.util.Arrays.stream(rawQuery.split("&"))
                .map(pair -> pair.split("=", 2))
                .filter(parts -> parts.length == 2)
                .collect(java.util.stream.Collectors.toMap(
                        parts -> urlDecode(parts[0]),
                        parts -> urlDecode(parts[1]),
                        (existing, replacement) -> existing));
    }

    private String urlDecode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    /**
     * Checks an API key with a real request: POST an empty heartbeat list. Hackatime answers 400 ("no data") or
     * 2xx when the key is valid, 401 when it isn't, 403 when the account is locked. Nothing is recorded.
     */
    private KeyStatus verifyCredentialsWithServer(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return KeyStatus.INVALID;
        }

        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .build();

            // Hackatime expects Basic base64(apiKey) - WITHOUT the RFC 7617 "user:" colon (that gives 401).
            String encoding = Base64.getEncoder().encodeToString(apiKey.getBytes(StandardCharsets.UTF_8));

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(HEARTBEATS_ENDPOINT))
                    .header("Authorization", "Basic " + encoding)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Hackatime-jetbrains-authenticator")
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.ofString("[]"))
                    .build();

            int statusCode = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();

            if ((statusCode >= 200 && statusCode < 300) || statusCode == 400) {
                Hackatime.log.info("Hackatime credentials verified.");
                return KeyStatus.VALID;
            }
            if (statusCode == 401) {
                Hackatime.log.warn("Hackatime rejected the API key (HTTP 401).");
                return KeyStatus.INVALID;
            }
            if (statusCode == 403) {
                Hackatime.log.warn("Hackatime account is locked or pending deletion (HTTP 403).");
                return KeyStatus.ACCOUNT_LOCKED;
            }
            Hackatime.log.warn("Unexpected status while verifying Hackatime credentials: " + statusCode);
            return KeyStatus.UNREACHABLE;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Hackatime.log.warn("Credential verification was interrupted.");
            return KeyStatus.UNREACHABLE;
        } catch (Exception e) {
            Hackatime.log.warn("Network error communicating with Hackatime servers: " + e.getMessage());
            return KeyStatus.UNREACHABLE;
        }
    }

    private static String accountLockedMessage() {
        return "Your Hackatime account is locked or pending deletion, so coding time can't be recorded.\n"
                + "Check https://hackatime.hackclub.com or ask in the Hack Club Slack.";
    }

    /**
     * No modal "connected" dialogs (D38). The status bar widget shows "Hackatime connected!", then "Start coding!".
     * Every login (first login, switch account, email link) also shows a "Hackatime is connected!" balloon, so a
     * switch is confirmed even when you don't look at the status bar. An IDE start stays quiet (status bar only).
     */
    private void announceConnected(String accountLabel, boolean afterLogin) {
        if (Hackatime.STATUS_BAR) {
            HackatimeTodayStats.announceConnected();
        }
        if (!afterLogin) {
            return;
        }
        String who = (accountLabel == null || accountLabel.isBlank()) ? "" : " Logged in as " + accountLabel + ".";
        invokeLaterUi(() -> {
            if (project.isDisposed()) {
                return;
            }
            // Notification content is rendered as HTML, and the account label comes from the server.
            NotificationGroupManager.getInstance().getNotificationGroup("Hackatime").createNotification(
                    DIALOG_TITLE, StringUtil.escapeXmlEntities("Hackatime is connected!" + who),
                    NotificationType.INFORMATION).notify(project.isDefault() ? null : project);
        });
    }

    private void showSuccess(String accountLabel) {
        announceConnected(accountLabel, true);
        invokeLaterUi(() -> {
            if (project.isDisposed()) {
                return;
            }
            if (postAuthCallback != null) {
                try {
                    postAuthCallback.run();
                } catch (Exception ex) {
                    Hackatime.log.warn("Post-login callback failed", ex);
                }
            }
        });
    }

    /**
     * Switch-account login without the embedded window: open the system browser and say why, because that browser
     * may still be signed in to the previous Hackatime account.
     */
    private void openSystemBrowserInstead(URI authorizeUri) {
        BrowserUtil.browse(authorizeUri);
        invokeLaterUi(() -> {
            if (project.isDisposed()) {
                return;
            }
            NotificationGroupManager.getInstance().getNotificationGroup("Hackatime").createNotification(
                    DIALOG_TITLE,
                    "The IDE's built-in browser isn't available, so Hackatime opened in your browser. To switch "
                            + "accounts there, sign out on hackatime.hackclub.com first.",
                    NotificationType.INFORMATION).notify(project.isDefault() ? null : project);
        });
    }

    private void showError(String message) {
        invokeLaterUi(() -> {
            if (project.isDisposed()) {
                return;
            }
            Messages.showErrorDialog(project, message, DIALOG_TITLE);
        });
    }

    // The ANSI escape code \u001B[33m makes the text yellow, and \u001B[0m resets it.
    private void dumpDiagnostic(String prefix, String message, Throwable e) {
        System.out.println("\u001B[33m=========================================\u001B[0m");
        System.out.println("\u001B[33m[" + prefix + "] DIAGNOSTIC DUMP\u001B[0m");
        System.out.println("\u001B[33mMESSAGE: " + message + "\u001B[0m");
        if (e != null) {
            System.out.println("\u001B[33mEXCEPTION: " + e + "\u001B[0m");
            System.out.println(
                    "\u001B[33mCAUSE: " + (e.getCause() != null ? e.getCause().toString() : "None") + "\u001B[0m");
        }
        System.out.println("\u001B[33m=========================================\u001B[0m");
    }

    /** Static page (nothing user-supplied in it, so nothing to escape): big animated RGB headline + subtitle. */
    private String getSuccessHtmlPage() {
        return """
                <!DOCTYPE html>
                <html lang='en'>
                <head>
                    <meta charset='UTF-8'>
                    <meta name='viewport' content='width=device-width, initial-scale=1'>
                    <title>Hackatime is connected!</title>
                    <style>
                        html, body { height: 100%; margin: 0; }
                        body { background: #000; color: #fff; display: flex; flex-direction: column;
                               justify-content: center; align-items: center; text-align: center;
                               padding: 0 16px; box-sizing: border-box;
                               font-family: 'Segoe UI', system-ui, -apple-system, Helvetica, Arial, sans-serif; }
                        h1 { margin: 0 0 24px; font-size: clamp(40px, 9vw, 112px); font-weight: 900;
                             line-height: 1.05; letter-spacing: -0.02em;
                             background: linear-gradient(90deg, #ff0000, #ff8000, #ffff00, #00ff00, #00ffff,
                                                         #0080ff, #8000ff, #ff00ff, #ff0000);
                             background-size: 200% auto; -webkit-background-clip: text; background-clip: text;
                             color: transparent; animation: rgb 3s linear infinite; }
                        p { margin: 0; font-size: clamp(18px, 3vw, 28px); font-weight: 600; color: #d0d0d0; }
                        @keyframes rgb { to { background-position: 200% center; } }
                        @media (prefers-reduced-motion: reduce) { h1 { animation: none; } }
                    </style>
                </head>
                <body>
                    <h1>HACKATIME IS CONNECTED!</h1>
                    <p>You can Return to Jetbrains now :)</p>
                </body>
                </html>
                """;
    }

    private String getFailureHtmlPage(String title, String errorMessage) {
        // title/errorMessage can come from the callback URL (error_description) - always escape them
        String safeTitle = StringUtil.escapeXmlEntities(title);
        String safeMessage = StringUtil.escapeXmlEntities(errorMessage);
        return "<!DOCTYPE html>\n" +
                "<html lang='en'>\n" +
                "<head>\n" +
                "    <meta charset='UTF-8'>\n" +
                "    <title>" + safeTitle + "</title>\n" +
                "    <style>\n" +
                "        body { background: #1a1a2e; color: #fff; font-family: 'Segoe UI', Tahoma, Geneva, Verdana, sans-serif; display: flex; justify-content: center; align-items: center; height: 100vh; margin: 0; }\n"
                +
                "        .card { background: #16213e; padding: 50px 40px; border-radius: 16px; text-align: center; box-shadow: 0 10px 40px rgba(239, 68, 68, 0.2); border: 2px solid #ef4444; max-width: 450px; }\n"
                +
                "        h2 { color: #ef4444; font-size: 28px; margin-bottom: 12px; }\n" +
                "        p { font-size: 16px; color: #a0aaba; line-height: 1.6; }\n" +
                "        .code-block { background: #0b0f19; color: #ef4444; padding: 12px; border-radius: 6px; font-family: monospace; margin-top: 20px; word-break: break-all; }\n"
                +
                "    </style>\n" +
                "</head>\n" +
                "<body>\n" +
                "    <div class='card'>\n" +
                "        <div style='font-size: 60px; margin-bottom: 20px;'>⚠️</div>\n" +
                "        <h2>" + safeTitle + "</h2>\n" +
                "        <p>The connection could not be established. Please trigger the setup from your IDE again.</p>\n"
                +
                "        <div class='code-block'>" + safeMessage + "</div>\n" +
                "    </div>\n" +
                "</body>\n" +
                "</html>";
    }
}
