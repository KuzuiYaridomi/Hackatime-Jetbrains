package com.hackatime.intellij.plugin.actions;

import com.hackatime.intellij.plugin.ai.AiActivitySync;
import com.hackatime.intellij.plugin.onboarding.HackatimeUiStateService;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ToggleAction;
import com.intellij.openapi.project.DumbAware;
import org.jetbrains.annotations.NotNull;

/**
 * Checkbox in the Hackatime menu: let hackatime-cli read AI agent transcripts (Claude Code, Codex…) and send them as
 * "ai coding". Off by default, like vscode-hackatime's "Hackatime: AI Transcript Sync" (D42).
 */
public final class HackatimeAiSyncToggleAction extends ToggleAction implements DumbAware {

    @Override
    public boolean isSelected(@NotNull AnActionEvent e) {
        return HackatimeUiStateService.aiTranscriptSyncEnabled();
    }

    @Override
    public void setSelected(@NotNull AnActionEvent e, boolean state) {
        HackatimeUiStateService ui = HackatimeUiStateService.getInstance();
        if (ui != null) {
            ui.setAiTranscriptSyncEnabled(state);
        }
        if (state) {
            // Schedule the first sync right away instead of waiting for the next editor event.
            AiActivitySync.onActivity();
        }
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}
