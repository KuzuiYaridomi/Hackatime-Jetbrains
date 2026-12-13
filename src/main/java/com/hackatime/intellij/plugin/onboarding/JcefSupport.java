package com.hackatime.intellij.plugin.onboarding;

import com.intellij.ui.jcef.JBCefApp;

/**
 * "Can the embedded login window run?" without touching any {@code org.cef} class. Since 2026.2 JCEF is a separate
 * bundled plugin ({@code com.intellij.modules.jcef}, optional dependency in plugin.xml). When it's missing or disabled,
 * loading {@link HackatimeEmbeddedLoginDialog} throws {@link NoClassDefFoundError}, so keep this check apart from it.
 */
final class JcefSupport {

    private JcefSupport() {
    }

    static boolean isSupported() {
        try {
            return JBCefApp.isSupported();
        } catch (Throwable t) { // NoClassDefFoundError (JCEF plugin absent) or JCEF failing to start
            return false;
        }
    }
}
