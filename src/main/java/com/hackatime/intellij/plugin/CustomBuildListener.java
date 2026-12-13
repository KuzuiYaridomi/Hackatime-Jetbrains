package com.hackatime.intellij.plugin;

import com.hackatime.intellij.plugin.ai.AiActivityDetector;
import com.intellij.openapi.project.Project;
import com.intellij.task.ProjectTaskContext;
import com.intellij.task.ProjectTaskListener;
import com.intellij.task.ProjectTaskManager;
import org.jetbrains.annotations.NotNull;

/**
 * Builds (Build Project, Rebuild, build before run…) → heartbeats get the "building" category while they run.
 * Build-tool task runs (Gradle/Maven) are caught by {@link CustomExecutionListener}. A build start ends AI agent mode,
 * like a task start in vscode-hackatime. Registered in plugin.xml (projectListeners).
 */
public final class CustomBuildListener implements ProjectTaskListener {

    private final Project project;

    public CustomBuildListener(@NotNull Project project) {
        this.project = project;
    }

    @Override
    public void started(@NotNull ProjectTaskContext context) {
        HeartbeatCategory.buildStarted(project);
        AiActivityDetector.forProject(project).humanTookOver();
        CustomEditorTabListener.heartbeatForSelectedEditor(project);
    }

    @Override
    public void finished(@NotNull ProjectTaskManager.Result result) {
        HeartbeatCategory.buildFinished(project);
        CustomEditorTabListener.heartbeatForSelectedEditor(project);
    }
}
