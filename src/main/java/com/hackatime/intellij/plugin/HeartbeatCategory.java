package com.hackatime.intellij.plugin;

import com.hackatime.intellij.plugin.ai.AiActivityDetector;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Picks the category for each heartbeat from what is happening right now (D21). There is no global toggle.
 * Priority: debugging > building > ai coding > code reviewing > coding (same chain as vscode-hackatime).
 * <ul>
 *   <li>debugging: a debug session of the project is running (whole session, like vscode-hackatime; D21).</li>
 *   <li>building: a build (Build menu) or a build-tool task run ({@link BuildRunDetector}) is running.</li>
 *   <li>ai coding: the project's AI agent mode ({@link AiActivityDetector#forProject}).</li>
 *   <li>code reviewing: a pull/merge request diff ({@link ReviewDiffDetector}, D47).</li>
 * </ul>
 */
public final class HeartbeatCategory {

    public static final String CODING = "coding";
    public static final String AI_CODING = "ai coding";
    public static final String DEBUGGING = "debugging";
    public static final String BUILDING = "building";
    public static final String CODE_REVIEWING = "code reviewing";

    /** Per project (location hash): how many debug sessions / builds are running. */
    private static final Map<String, AtomicInteger> DEBUG_SESSIONS = new ConcurrentHashMap<>();
    private static final Map<String, AtomicInteger> BUILDS = new ConcurrentHashMap<>();

    private HeartbeatCategory() {
    }

    public static @NotNull String resolve(@Nullable Project project, @Nullable Editor editor) {
        boolean reviewing;
        try {
            reviewing = ReviewDiffDetector.isReviewDiff(project, editor);
        } catch (RuntimeException e) {
            reviewing = false;
        }
        return pick(isDebugging(project), isBuilding(project), AiActivityDetector.forProject(project).isAgentMode(),
                reviewing);
    }

    /** The priority rule on its own (unit-tested). */
    static @NotNull String pick(boolean debugging, boolean building, boolean aiAgent, boolean reviewingPullRequest) {
        if (debugging) return DEBUGGING;
        if (building) return BUILDING;
        if (aiAgent) return AI_CODING;
        if (reviewingPullRequest) return CODE_REVIEWING;
        return CODING;
    }

    static void debugStarted(@NotNull Project project) {
        counter(DEBUG_SESSIONS, project).incrementAndGet();
    }

    static void debugStopped(@NotNull Project project) {
        decrement(counter(DEBUG_SESSIONS, project));
    }

    static void buildStarted(@NotNull Project project) {
        counter(BUILDS, project).incrementAndGet();
    }

    static void buildFinished(@NotNull Project project) {
        decrement(counter(BUILDS, project));
    }

    static boolean isDebugging(@Nullable Project project) {
        return project != null && counter(DEBUG_SESSIONS, project).get() > 0;
    }

    static boolean isBuilding(@Nullable Project project) {
        return project != null && counter(BUILDS, project).get() > 0;
    }

    private static AtomicInteger counter(Map<String, AtomicInteger> map, Project project) {
        return map.computeIfAbsent(project.getLocationHash(), k -> new AtomicInteger());
    }

    private static void decrement(AtomicInteger counter) {
        counter.updateAndGet(v -> Math.max(0, v - 1));
    }
}
