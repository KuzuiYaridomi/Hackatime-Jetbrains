package com.hackatime.intellij.plugin.ai;

import com.hackatime.intellij.plugin.Hackatime;
import com.hackatime.intellij.plugin.onboarding.HackatimeUiStateService;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Asks hackatime-cli to read AI agent transcripts (Claude Code, Codex, Cursor, Copilot…) and send them as
 * "ai coding" heartbeats ({@code --sync-ai-activity}). Only when the user turned on "Sync AI Agent Transcripts" (off by
 * default, like vscode-hackatime). Normal heartbeats are sent with {@code --sync-ai-disabled}, so this is the only
 * place transcripts are read (D42).
 *
 * <p>Debounced like vscode-hackatime: every bit of IDE activity pushes the sync back, and it runs once things have been
 * quiet for {@link #QUIET_MS}. Unlike vscode it also runs at least every {@link #MAX_WAIT_MS} while you keep working,
 * because nothing else reads the transcripts here. hackatime-cli keeps its own state file, so a sync never sends the
 * same AI activity twice.
 */
public final class AiActivitySync {

    static final long QUIET_MS = 120_000;
    static final long MAX_WAIT_MS = 10 * 60_000;

    private static volatile long lastActivityMs = 0;
    private static volatile long lastSyncMs = 0;
    private static ScheduledFuture<?> pending = null;
    private static boolean disposed = false;

    private AiActivitySync() {
    }

    /** Called on any IDE activity. Cheap: at most one timer exists at a time. */
    public static void onActivity() {
        long now = System.currentTimeMillis();
        lastActivityMs = now;
        if (!HackatimeUiStateService.aiTranscriptSyncEnabled()) {
            return;
        }
        synchronized (AiActivitySync.class) {
            if (lastSyncMs == 0) {
                lastSyncMs = now; // the max wait counts from the first activity after start / enabling
            }
            if (disposed || (pending != null && !pending.isDone())) {
                return;
            }
            pending = AppExecutorUtil.getAppScheduledExecutorService()
                    .schedule(AiActivitySync::fire, QUIET_MS, TimeUnit.MILLISECONDS);
        }
    }

    private static void fire() {
        long now = System.currentTimeMillis();
        long wait = delayUntilSync(lastActivityMs, lastSyncMs, now);
        synchronized (AiActivitySync.class) {
            if (disposed) {
                return;
            }
            if (wait > 0) {
                pending = AppExecutorUtil.getAppScheduledExecutorService()
                        .schedule(AiActivitySync::fire, wait, TimeUnit.MILLISECONDS);
                return;
            }
            pending = null;
            lastSyncMs = now;
        }
        if (!HackatimeUiStateService.aiTranscriptSyncEnabled()) {
            return;
        }
        ApplicationManager.getApplication().executeOnPooledThread(Hackatime::syncAiActivity);
    }

    /** Milliseconds until the next sync: after {@link #QUIET_MS} of quiet, but no later than {@link #MAX_WAIT_MS}. */
    static long delayUntilSync(long lastActivityMs, long lastSyncMs, long now) {
        long quietLeft = lastActivityMs + QUIET_MS - now;
        long maxWaitLeft = lastSyncMs + MAX_WAIT_MS - now;
        return Math.max(0, Math.min(quietLeft, maxWaitLeft));
    }

    /** Stops the timer (plugin disposed). */
    public static void dispose() {
        synchronized (AiActivitySync.class) {
            disposed = true;
            if (pending != null) {
                pending.cancel(false);
                pending = null;
            }
        }
    }
}
