package com.hackatime.intellij.plugin.onboarding;

import com.hackatime.intellij.plugin.Hackatime;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefLoadHandlerAdapter;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.jcef.JBCefBrowser;
import com.intellij.ui.jcef.JBCefCookieManager;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.event.ActionEvent;
import java.net.URI;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Hackatime login inside the IDE (JCEF / embedded Chromium).
 *
 * Why: Hackatime ignores OAuth prompt=login/select_account, so in the user's normal browser an existing Hackatime
 * session is silently reused and the login page never shows. JCEF has its own cookie jar; we delete the Hackatime
 * and identity-provider cookies first, so the user always sees the real sign-in page and can pick any account.
 *
 * The OAuth result still arrives through the loopback callback server in HackatimeOnboardingService, so the flow
 * also completes if the user finishes in another browser (e.g. an email magic link). See docs/agents/account-switching.md.
 */
final class HackatimeEmbeddedLoginDialog extends DialogWrapper {

    /** Sessions for these sites are cleared before each login so no previous account is reused. */
    private static final List<String> COOKIE_URLS = List.of(
            "https://hackatime.hackclub.com",
            "https://auth.hackclub.com",
            "https://slack.com",
            "https://hackclub.slack.com",
            "https://app.slack.com");

    /** If the login page hasn't loaded by then, explain and offer the system browser (the window keeps trying). */
    private static final long SLOW_START_HINT_MS = 15_000;

    private final URI authorizeUri;
    private final JBCefBrowser browser;
    private volatile boolean switchedToSystemBrowser = false;
    /** Set once the embedded browser finished loading a page, i.e. JCEF is alive. */
    private volatile boolean pageLoaded = false;
    private JPanel slowStartBanner;

    HackatimeEmbeddedLoginDialog(@Nullable Project project, @NotNull URI authorizeUri) {
        super(project, true);
        this.authorizeUri = authorizeUri;
        // NOT registered as a child of the dialog's disposable: Disposer disposes children first, which would kill
        // the browser while its component is still in the window -> JBCefOsrComponent.removeNotify crashes.
        // It's disposed in dispose() below, after the window is gone.
        this.browser = JBCefBrowser.createBuilder().build();
        // Hackatime's pages only paint their own content box; without this the embedded browser shows the IDE's
        // grey around it. Black matches Hackatime's dark UI before the page loads...
        browser.setPageBackgroundColor(PAGE_BACKGROUND);
        // ...and after each load we stretch the page's own background over the whole viewport.
        browser.getJBCefClient().addLoadHandler(new CefLoadHandlerAdapter() {
            @Override
            public void onLoadEnd(CefBrowser cefBrowser, CefFrame frame, int httpStatusCode) {
                if (frame != null && frame.isMain()) {
                    cefBrowser.executeJavaScript(FILL_VIEWPORT_JS, frame.getURL(), 0);
                    if (!pageLoaded) {
                        pageLoaded = true;
                        // The browser came alive after all (e.g. a slow PC): hide the hint again.
                        ApplicationManager.getApplication().invokeLater(() -> setSlowStartBannerVisible(false),
                                ModalityState.any());
                    }
                }
            }
        }, browser.getCefBrowser());
        setTitle("Log In to Hackatime");
        init();
        clearCookiesThenLoad();
    }

    private static final String PAGE_BACKGROUND = "#000000";

    /** Copies the body's background to <html> and makes the page at least as tall as the window. */
    private static final String FILL_VIEWPORT_JS =
            "(function(){try{"
                    + "var d=document.documentElement,b=document.body;if(!b)return;"
                    + "var c=getComputedStyle(b).backgroundColor;"
                    + "if(!c||c==='transparent'||c==='rgba(0, 0, 0, 0)'){c='" + PAGE_BACKGROUND + "';}"
                    + "d.style.background=c;d.style.minHeight='100%';b.style.minHeight='100vh';"
                    + "}catch(e){}})();";

    boolean switchedToSystemBrowser() {
        return switchedToSystemBrowser;
    }

    @Override
    protected void dispose() {
        super.dispose();           // window + Swing components first...
        Disposer.dispose(browser); // ...then the embedded browser
    }

    private void clearCookiesThenLoad() {
        JBCefCookieManager cookies = browser.getJBCefCookieManager();
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            long started = System.currentTimeMillis();
            List<Future<Boolean>> pending = new java.util.ArrayList<>();
            for (String url : COOKIE_URLS) {
                try {
                    pending.add(cookies.deleteCookies(url, null));
                } catch (Exception e) {
                    Hackatime.log.info("Couldn't clear embedded-browser cookies for " + url + ": " + e.getMessage());
                }
            }
            // Total budget of 3 s: a slow cookie store must never leave the login window blank.
            long deadline = started + 3_000;
            for (Future<Boolean> future : pending) {
                try {
                    future.get(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                } catch (Exception e) {
                    Hackatime.log.info("Embedded-browser cookie clearing didn't finish in time; loading anyway.");
                    break;
                }
            }
            Hackatime.log.info("Opening embedded Hackatime login (cookie clearing took "
                    + (System.currentTimeMillis() - started) + " ms)");
            ApplicationManager.getApplication().invokeLater(() -> {
                if (!isDisposed()) {
                    browser.loadURL(authorizeUri.toString());
                    scheduleSlowStartHint();
                }
            }, ModalityState.any());
        });
    }

    /**
     * The built-in browser (JCEF) runs as a separate Chromium process. On slow or low-memory PCs it can take minutes
     * to start, or never start ("Startup JCEF test is failed" in idea.log), and the window would just stay blank.
     */
    private void scheduleSlowStartHint() {
        AppExecutorUtil.getAppScheduledExecutorService().schedule(() ->
                ApplicationManager.getApplication().invokeLater(() -> {
                    if (isDisposed() || pageLoaded) return;
                    Hackatime.log.info("Embedded Hackatime login: no page after " + SLOW_START_HINT_MS / 1000
                            + " s (the built-in browser may not have started); offering the system browser.");
                    setSlowStartBannerVisible(true);
                }, ModalityState.any()),
                SLOW_START_HINT_MS, TimeUnit.MILLISECONDS);
    }

    private void setSlowStartBannerVisible(boolean visible) {
        if (isDisposed() || slowStartBanner == null || slowStartBanner.isVisible() == visible) return;
        slowStartBanner.setVisible(visible);
        slowStartBanner.getParent().revalidate();
        slowStartBanner.getParent().repaint();
    }

    private JPanel createSlowStartBanner() {
        JPanel banner = new JPanel(new BorderLayout(JBUI.scale(12), 0));
        banner.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border()),
                JBUI.Borders.empty(8, 12)));
        JBLabel text = new JBLabel("<html><b>The login page isn't loading.</b><br>"
                + "The IDE's built-in browser can be very slow to start (or not start at all) on slower PCs. "
                + "It keeps trying here, or you can log in with your own browser.</html>");
        JButton openBrowser = new JButton("Open My Browser");
        openBrowser.addActionListener(e -> switchToSystemBrowser());
        JPanel buttonHolder = new JPanel(new BorderLayout());
        buttonHolder.setOpaque(false);
        buttonHolder.add(openBrowser, BorderLayout.NORTH);
        banner.add(text, BorderLayout.CENTER);
        banner.add(buttonHolder, BorderLayout.EAST);
        banner.setVisible(false);
        return banner;
    }

    /** Asks first, because the system browser reuses whatever Hackatime account it's signed in to. */
    private void switchToSystemBrowser() {
        int choice = Messages.showOkCancelDialog(getContentPanel(),
                "Your browser will connect whichever Hackatime account it is already signed in to.\n\n"
                        + "To use a different account there, sign out on hackatime.hackclub.com first.\n"
                        + "To pick an account right here, stay in this window.",
                "Use My Browser?", "Open My Browser", "Stay Here", Messages.getQuestionIcon());
        if (choice != Messages.OK) {
            return;
        }
        switchedToSystemBrowser = true;
        BrowserUtil.browse(authorizeUri);
        close(CANCEL_EXIT_CODE);
    }

    @Override
    protected @Nullable JComponent createCenterPanel() {
        JPanel panel = new JPanel(new BorderLayout());
        slowStartBanner = createSlowStartBanner();
        panel.add(slowStartBanner, BorderLayout.NORTH);
        panel.add(browser.getComponent(), BorderLayout.CENTER);
        // Login-card shaped: Hackatime's sign-in card is ~450px wide, so a wide window only adds empty space.
        panel.setPreferredSize(JBUI.size(560, 700));
        panel.setBackground(java.awt.Color.BLACK);
        return panel;
    }

    @Override
    protected Action @NotNull [] createActions() {
        return new Action[] { getCancelAction() };
    }

    @Override
    protected Action @NotNull [] createLeftSideActions() {
        // Escape hatch, e.g. when a sign-in provider refuses embedded browsers. The user's browser keeps its own
        // Hackatime session (that's the whole reason this window exists), so say so before switching.
        Action useSystemBrowser = new DialogWrapperAction("Use My Browser…") {
            @Override
            protected void doAction(ActionEvent e) {
                switchToSystemBrowser();
            }
        };
        return new Action[] { useSystemBrowser };
    }
}
