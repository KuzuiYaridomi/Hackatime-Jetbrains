package com.hackatime.intellij.plugin.actions;

import com.hackatime.intellij.plugin.onboarding.HackatimeUiStateService;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ToggleAction;
import com.intellij.openapi.project.DumbAware;
import org.jetbrains.annotations.NotNull;

/** Checkbox in the Hackatime menu: warn when a project has no Git repository (see HackClubChecks). */
public final class HackatimeGitAlertsToggleAction extends ToggleAction implements DumbAware {

    @Override
    public boolean isSelected(@NotNull AnActionEvent e) {
        HackatimeUiStateService ui = HackatimeUiStateService.getInstance();
        return ui == null || ui.isGitRepoAlertsEnabled();
    }

    @Override
    public void setSelected(@NotNull AnActionEvent e, boolean state) {
        HackatimeUiStateService ui = HackatimeUiStateService.getInstance();
        if (ui != null) {
            ui.setGitRepoAlertsEnabled(state);
        }
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}
