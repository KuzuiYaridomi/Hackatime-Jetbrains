package com.hackatime.intellij.plugin;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Set;

/**
 * Decides whether a run configuration is a build-tool task run (Gradle, Maven, sbt) that should count as "building".
 * Mirrors vscode-hackatime, where every task except background/"watch" tasks is "building": here a task run counts
 * unless its name says it runs, serves, watches or tests something. Pure logic, unit-tested.
 */
final class BuildRunDetector {

    /** Run configuration classes that execute build-tool tasks (matched as substrings of the class name). */
    private static final String[] TASK_RUN_CLASSES = {
            "ExternalSystemRunConfiguration", // Gradle (and other external systems) on the platform API
            "GradleRunConfiguration",
            "MavenRunConfiguration",
            "SbtRunConfiguration",
    };

    /** Name words of task runs that run the app, a server, a watcher or tests: not a build. */
    private static final Set<String> NOT_A_BUILD = Set.of(
            "run", "bootrun", "runide", "serve", "dev", "watch", "continuous", "hot", "reload", "test", "tests",
            "check");

    private BuildRunDetector() {
    }

    static boolean isBuildRun(@Nullable String runProfileClassName, @Nullable String runProfileName) {
        if (runProfileClassName == null || !isTaskRun(runProfileClassName)) {
            return false;
        }
        if (runProfileName == null || runProfileName.isBlank()) {
            return true;
        }
        for (String word : runProfileName.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (NOT_A_BUILD.contains(word)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isTaskRun(String className) {
        for (String taskRunClass : TASK_RUN_CLASSES) {
            if (className.contains(taskRunClass)) {
                return true;
            }
        }
        return false;
    }
}
