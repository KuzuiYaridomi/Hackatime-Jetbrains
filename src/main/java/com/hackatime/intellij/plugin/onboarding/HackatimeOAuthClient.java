package com.hackatime.intellij.plugin.onboarding;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.hackatime.intellij.plugin.Hackatime;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

public final class HackatimeOAuthClient {

    public static final String CLIENT_ID = "MeU8_w5kh8F8HURh98FxJ00-u7lWVSEX7hGzXmJLlXg";

    private static final URI AUTHORIZE_ENDPOINT = URI.create("https://hackatime.hackclub.com/oauth/authorize");
    private static final URI TOKEN_ENDPOINT = URI.create("https://hackatime.hackclub.com/oauth/token");
    private static final URI API_KEYS_ENDPOINT = URI
            .create("https://hackatime.hackclub.com/api/v1/authenticated/api_keys");
    private static final URI ME_ENDPOINT = URI.create("https://hackatime.hackclub.com/api/v1/authenticated/me");
    private static final String DEFAULT_SCOPE = "profile read";

    private final HttpClient httpClient;
    private final SecureRandom secureRandom;

    public HackatimeOAuthClient() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.secureRandom = new SecureRandom();
    }

    public String newState() {
        return randomUrlSafeString(32);
    }

    public String newCodeVerifier() {
        return randomUrlSafeString(64);
    }

    public String codeChallenge(String codeVerifier) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(codeVerifier.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hashed);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Failed to create PKCE code challenge.", e);
        }
    }

    public URI buildAuthorizeUri(String redirectUri, String state, String codeChallenge) {
        String query = "client_id=" + urlEncode(CLIENT_ID)
                + "&redirect_uri=" + urlEncode(redirectUri)
                + "&response_type=code"
                + "&scope=" + urlEncode(DEFAULT_SCOPE)
                + "&state=" + urlEncode(state)
                + "&code_challenge=" + urlEncode(codeChallenge)
                + "&code_challenge_method=S256";
        // NOTE: Hackatime (Doorkeeper, no OpenID Connect) ignores prompt=select_account/login, so those params were
        // removed. Account switching needs a cookie-free browser instead - see docs/agents/account-switching.md.

        return URI.create(AUTHORIZE_ENDPOINT + "?" + query);
    }

    public String exchangeCodeForToken(String code, String codeVerifier, String redirectUri)
            throws IOException, InterruptedException {
        String form = "grant_type=authorization_code"
                + "&client_id=" + urlEncode(CLIENT_ID)
                + "&code=" + urlEncode(code)
                + "&redirect_uri=" + urlEncode(redirectUri)
                + "&code_verifier=" + urlEncode(codeVerifier);

        HttpRequest request = HttpRequest.newBuilder(TOKEN_ENDPOINT)
                .timeout(Duration.ofSeconds(25))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();

        HttpResponse<String> response = httpClient.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        ensureSuccess(response, "token exchange");

        JsonObject json = parseJsonObject(response.body(), "token exchange");

        // FIX: used gemini to debug below
        if (json.has("access_token") && !json.get("access_token").isJsonNull()) {
            return json.get("access_token").getAsString();
        }
        throw new IllegalStateException(
                "Hackatime token response missing explicit structural 'access_token' property.");
    }

    public String fetchApiKey(String accessToken) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(API_KEYS_ENDPOINT)
                .timeout(Duration.ofSeconds(25))
                .header("Authorization", "Bearer " + accessToken)
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        ensureSuccess(response, "api key fetch");

        JsonObject json = parseJsonObject(response.body(), "api key fetch");

        // get tokan
        if (json.has("token") && !json.get("token").isJsonNull()) {
            return json.get("token").getAsString();
        }

        // incase the field goes wrong above
        if (json.has("api_key") && !json.get("api_key").isJsonNull()) {
            return json.get("api_key").getAsString();
        }
        if (json.has("data") && json.get("data").isJsonObject()) {
            JsonObject data = json.getAsJsonObject("data");
            if (data.has("api_key") && !data.get("api_key").isJsonNull()) {
                return data.get("api_key").getAsString();
            }
        }
        throw new IllegalStateException(
                "Hackatime API key response missing explicit structural 'token' or 'api_key' property.");
    }

    public JsonObject fetchProfile(String accessToken) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(ME_ENDPOINT)
                .timeout(Duration.ofSeconds(25))
                .header("Authorization", "Bearer " + accessToken)
                .GET()
                .build();

        HttpResponse<String> response = httpClient.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        ensureSuccess(response, "profile fetch");

        return parseJsonObject(response.body(), "profile fetch");
    }

    /**
     * Human-readable account label from a /me response: first email, else Slack id, else GitHub username.
     * Returns null when none is present.
     */
    public static String profileDisplayName(JsonObject profile) {
        if (profile == null) {
            return null;
        }
        if (profile.has("emails") && profile.get("emails").isJsonArray()) {
            for (JsonElement email : profile.getAsJsonArray("emails")) {
                if (email.isJsonPrimitive() && !email.getAsString().isBlank()) {
                    return email.getAsString();
                }
            }
        }
        if (profile.has("slack_id") && profile.get("slack_id").isJsonPrimitive()) {
            return "Slack " + profile.get("slack_id").getAsString();
        }
        if (profile.has("github_username") && profile.get("github_username").isJsonPrimitive()) {
            return "GitHub @" + profile.get("github_username").getAsString();
        }
        return null;
    }

    private void ensureSuccess(HttpResponse<String> response, String action) {
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return;
        }

        // The raw body stays out of the dialog and stdout (KI-59); it's only in idea.log with Debug on.
        String body = response.body() == null ? "" : response.body().trim();
        if (body.length() > 500) {
            body = body.substring(0, 500) + "…";
        }
        Hackatime.log.debug("Hackatime " + action + " failed with HTTP " + status + ", body: " + body);
        String errorMessage = "Hackatime " + action + " failed (HTTP " + status + "). " + nextStepHint(status);

        // Trigger the yellow dump to the console
        dumpDiagnostic("OAUTH_FAILURE", errorMessage, null);

        throw new IllegalStateException(errorMessage);
    }

    /** What the user can do about a failed request, by HTTP status. */
    static String nextStepHint(int status) {
        if (status == 400 || status == 401 || status == 403) {
            return "Hackatime didn't accept the login. Please try logging in again.";
        }
        if (status == 429) {
            return "Too many attempts. Wait a minute, then try again.";
        }
        if (status >= 500) {
            return "Hackatime is having trouble right now. Please try again in a few minutes.";
        }
        return "Please try again. If it keeps failing, turn on Debug in Hackatime Settings and check idea.log.";
    }

    private JsonObject parseJsonObject(String body, String action) {
        if (body == null || body.isBlank()) {
            throw new IllegalStateException("Hackatime " + action + " returned an empty response.");
        }

        try {
            JsonElement element = JsonParser.parseString(body);
            if (!element.isJsonObject()) {
                throw new IllegalStateException("Hackatime " + action + " did not return a JSON object.");
            }
            return element.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new IllegalStateException("Hackatime " + action + " returned invalid JSON.", e);
        }
    }

    private String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String randomUrlSafeString(int byteCount) {
        byte[] bytes = new byte[byteCount];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // The ANSI escape code \u001B[33m makes the text yellow, and \u001B[0m resets
    // it.
    private void dumpDiagnostic(String prefix, String message, Throwable e) {
        System.out.println("\u001B[33m=========================================\u001B[0m");
        System.out.println("\u001B[33m[" + prefix + "] DIAGNOSTIC DUMP\u001B[0m");
        System.out.println("\u001B[33mMESSAGE: " + message + "\u001B[0m");
        if (e != null) {
            System.out.println("\u001B[33mEXCEPTION: " + e.toString() + "\u001B[0m");
            System.out.println(
                    "\u001B[33mCAUSE: " + (e.getCause() != null ? e.getCause().toString() : "None") + "\u001B[0m");
        }
        System.out.println("\u001B[33m=========================================\u001B[0m");
    }
}
