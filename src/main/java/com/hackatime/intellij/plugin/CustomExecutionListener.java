package com.hackatime.intellij.plugin;

import com.hackatime.intellij.plugin.ai.AiActivityDetector;
import com.intellij.execution.ExecutionListener;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Runs and debug sessions → categories, like vscode-hackatime's debug-session and task events:
 * <ul>
 *   <li>a debug session → "debugging" while it runs (the whole session, D21);</li>
 *   <li>a build-tool task run (Gradle {@code build}, Maven {@code package}…, see {@link BuildRunDetector}) →
 *       "building" while it runs.</li>
 * </ul>
 * Starting either ends AI agent mode, as in vscode-hackatime: the human started it.
 * Registered in plugin.xml (projectListeners), so the platform creates one per project and removes it on close.
 */
public final class CustomExecutionListener implements ExecutionListener {

    private final Project project;
    /** Build task runs we counted, so start and end always balance. */
    private final Set<ProcessHandler> buildRuns = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));

    public CustomExecutionListener(@NotNull Project project) {
        this.project = project;
    }

    @Override
    public void processStarted(@NotNull String executorId, @NotNull ExecutionEnvironment env,
                               @NotNull ProcessHandler handler) {
        try {
            if (DefaultDebugExecutor.EXECUTOR_ID.equals(executorId)) {
                HeartbeatCategory.debugStarted(project);
                AiActivityDetector.forProject(project).humanTookOver();
                CustomEditorTabListener.heartbeatForSelectedEditor(project);
            } else if (isBuildRun(env) && buildRuns.add(handler)) {
                HeartbeatCategory.buildStarted(project);
                AiActivityDetector.forProject(project).humanTookOver();
                CustomEditorTabListener.heartbeatForSelectedEditor(project);
            }
        } catch (Exception e) {
            Hackatime.debugException(e);
        }
    }

    @Override
    public void processTerminated(@NotNull String executorId, @NotNull ExecutionEnvironment env,
                                  @NotNull ProcessHandler handler, int exitCode) {
        try {
            if (DefaultDebugExecutor.EXECUTOR_ID.equals(executorId)) {
                HeartbeatCategory.debugStopped(project);
                CustomEditorTabListener.heartbeatForSelectedEditor(project);
            } else if (buildRuns.remove(handler)) {
                HeartbeatCategory.buildFinished(project);
                CustomEditorTabListener.heartbeatForSelectedEditor(project);
            }
        } catch (Exception e) {
            Hackatime.debugException(e);
        }
    }

    private static boolean isBuildRun(@NotNull ExecutionEnvironment env) {
        RunProfile profile = env.getRunProfile();
        return BuildRunDetector.isBuildRun(profile.getClass().getName(), profile.getName());
    }
}
