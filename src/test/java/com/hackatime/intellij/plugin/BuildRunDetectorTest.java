package com.hackatime.intellij.plugin;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BuildRunDetectorTest {

    private static final String GRADLE = "org.jetbrains.plugins.gradle.service.execution.GradleRunConfiguration";
    private static final String EXTERNAL = "com.intellij.openapi.externalSystem.service.execution.ExternalSystemRunConfiguration";
    private static final String MAVEN = "org.jetbrains.idea.maven.execution.MavenRunConfiguration";

    @Test
    public void buildTasksAreBuilding() {
        assertTrue(BuildRunDetector.isBuildRun(GRADLE, "intellij-hackatime-testing [build]"));
        assertTrue(BuildRunDetector.isBuildRun(GRADLE, "AmongUs:assemble"));
        assertTrue(BuildRunDetector.isBuildRun(EXTERNAL, "kotlin build"));
        assertTrue(BuildRunDetector.isBuildRun(GRADLE, "jsBrowserProductionWebpack"));
        assertTrue(BuildRunDetector.isBuildRun(MAVEN, "app [clean,package]"));
        assertTrue(BuildRunDetector.isBuildRun(GRADLE, null));
    }

    @Test
    public void runServeWatchAndTestTasksAreNot() {
        assertFalse(BuildRunDetector.isBuildRun(GRADLE, "desktopApp with Hot Reload"));
        assertFalse(BuildRunDetector.isBuildRun(GRADLE, "app [run]"));
        assertFalse(BuildRunDetector.isBuildRun(GRADLE, "server [bootRun]"));
        assertFalse(BuildRunDetector.isBuildRun(GRADLE, "plugin [runIde]"));
        assertFalse(BuildRunDetector.isBuildRun(GRADLE, "lib [test]"));
        assertFalse(BuildRunDetector.isBuildRun(GRADLE, "build --continuous"));
    }

    @Test
    public void normalRunConfigurationsAreNot() {
        assertFalse(BuildRunDetector.isBuildRun("com.intellij.execution.application.ApplicationConfiguration", "build"));
        assertFalse(BuildRunDetector.isBuildRun("org.jetbrains.kotlin.idea.run.KotlinRunConfiguration", "MainKt"));
        assertFalse(BuildRunDetector.isBuildRun(null, "build"));
    }
}
