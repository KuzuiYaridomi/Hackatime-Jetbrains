package com.hackatime.intellij.plugin.actions;

import com.hackatime.intellij.plugin.onboarding.HackatimeOnboardingService;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** "Log In / Switch Account…": always shows the Hackatime login page (fresh in-IDE browser window). */
public final class HackatimeLoginAction extends AnAction implements DumbAware {

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        startLogin(e.getProject());
    }

    /** Opens the embedded Hackatime login (falls back to the system browser). Call on the EDT, not from a modal dialog. */
    public static void startLogin(@Nullable Project project) {
        Project target = project != null && !project.isDisposed()
                ? project : ProjectManager.getInstance().getDefaultProject();
        new HackatimeOnboardingService(target).forceStart(null);
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}
