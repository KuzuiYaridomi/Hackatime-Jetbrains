package com.hackatime.intellij.plugin;

import com.hackatime.intellij.plugin.ai.AiActivitySync;
import com.intellij.openapi.application.ApplicationActivationListener;
import com.intellij.openapi.wm.IdeFrame;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.openapi.wm.ex.ToolWindowManagerListener;
import org.jetbrains.annotations.NotNull;

/**
 * Activity outside the editor (coming back to the IDE, using tool windows such as an AI chat or the terminal).
 * It doesn't create heartbeats; it only keeps the AI transcript sync timer ({@link AiActivitySync}) up to date.
 * Registered in plugin.xml twice: as an application listener (activation) and a project listener (tool windows).
 */
public final class CustomActivityListener implements ApplicationActivationListener, ToolWindowManagerListener {

    @Override
    public void applicationActivated(@NotNull IdeFrame ideFrame) {
        AiActivitySync.onActivity();
    }

    @Override
    public void stateChanged(@NotNull ToolWindowManager toolWindowManager) {
        AiActivitySync.onActivity();
    }
}
