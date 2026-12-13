package com.hackatime.intellij.plugin;

import com.hackatime.intellij.plugin.onboarding.HackClubChecks;
import com.hackatime.intellij.plugin.onboarding.HackatimeOnboardingService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Runs after each project opens (in the background).
 * 1. Starts the Hackatime tracking service (only the first call does anything).
 * 2. Runs Hackatime Login / config verification (once per IDE session).
 * 3. Runs the Hack Club checks (hidden names, WakaTime also enabled; once per IDE session).
 *
 * ProjectActivity is a Kotlin "suspend" interface; implementing it from Java means returning Unit.INSTANCE
 * synchronously. Everything here is quick - slow work is pushed to pooled threads.
 */
public final class HackatimeStartupActivity implements ProjectActivity {

    @Override
    public @Nullable Object execute(@NotNull Project project, @NotNull Continuation<? super Unit> continuation) {
        Hackatime.getInstance().ensureStarted();
        new HackatimeOnboardingService(project).start();
        HackClubChecks.runStartupChecks(project);
        return Unit.INSTANCE;
    }
}
