package com.hackatime.intellij.plugin.ai;

import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Decides whether an edit was made by a human or by AI, so heartbeats carry honest {@code ai_line_changes} /
 * {@code human_line_changes} and the {@code "ai coding"} category (D40). Pure logic with an injectable clock, so the
 * rules are unit-tested. The IDE listeners feed it events, {@link com.hackatime.intellij.plugin.Hackatime} asks it
 * questions.
 *
 * <p>Three kinds of AI activity:
 * <ul>
 *   <li><b>Agent mode</b> ("ai coding" category): an action from an AI plugin edits a document, or a burst of large
 *       inserts arrives faster than anyone types or pastes while no IDE action is running (streamed agent edits).
 *       Agent mode ends when the human types again for real, switches file or saves.</li>
 *   <li><b>Accepted inline completion</b> (Tab on Copilot / AI Assistant / Full Line): the inserted lines count as
 *       AI lines, but the category stays "coding", because the human is actively writing code.</li>
 *   <li><b>External reloads</b> (git pull, an agent CLI writing files): not tracked here at all. AI CLIs are covered
 *       by wakatime-cli's transcript sync ({@link AiActivitySync}).</li>
 * </ul>
 * Logic adapted from hackclub/vscode-hackatime's AI detection, using IntelliJ's action and keystroke signals.
 *
 * <p>One detector per IDE project ({@link #forProject}): an agent working in one window must never turn typing in
 * another window into "ai coding". vscode-hackatime has one state per window, which is the same thing there.
 */
public final class AiActivityDetector {

    /** What kind of change a document event was. */
    public enum ChangeKind { HUMAN, AI_AGENT, AI_COMPLETION, OTHER }

    /** Large inserts closer together than this count as one burst. */
    static final long BURST_WINDOW_MS = 500;
    /** More than this many large inserts already in the burst window → the next one switches on agent mode. */
    static final int BURST_THRESHOLD = 3;
    /** Agent mode ends once the human made 2+ small edits and then paused this long. */
    static final long HUMAN_TAKEOVER_MS = 1_000;
    /** An action that never reported "finished" (exception, odd plugin) stops counting after this. */
    static final long STALE_ACTION_MS = 60_000;

    /** Detectors by project location hash ("" = activity without a project). */
    private static final Map<String, AiActivityDetector> BY_PROJECT = new ConcurrentHashMap<>();

    private final LongSupplier clock;

    private boolean agentMode = false;
    private int humanEditsDuringAgent = 0;
    private long lastHumanEditMs = 0;
    private final Deque<Long> largeInserts = new ArrayDeque<>();

    private int aiActionDepth = 0;
    private long aiActionStartedMs = 0;
    private int completionDepth = 0;
    private long completionStartedMs = 0;
    private int ideActionDepth = 0;
    private long ideActionStartedMs = 0;

    AiActivityDetector(@NotNull LongSupplier clock) {
        this.clock = clock;
    }

    /** The detector for {@code project} (null = activity outside any project). */
    public static @NotNull AiActivityDetector forProject(@Nullable Project project) {
        return forKey(project == null || project.isDefault() ? "" : project.getLocationHash());
    }

    static @NotNull AiActivityDetector forKey(@NotNull String key) {
        return BY_PROJECT.computeIfAbsent(key, k -> new AiActivityDetector(System::currentTimeMillis));
    }

    /** Drops a closed project's state. */
    public static void forget(@NotNull Project project) {
        BY_PROJECT.remove(project.getLocationHash());
    }

    // ---- action tracking (AnActionListener) ----

    /** An action is about to run. {@code kind} comes from {@link AiPlugins#classify}. */
    public synchronized void actionStarted(@NotNull AiPlugins.ActionKind kind) {
        long now = clock.getAsLong();
        switch (kind) {
            case AI_COMPLETION:
                completionDepth++;
                completionStartedMs = now;
                break;
            case AI_ACTION:
                aiActionDepth++;
                aiActionStartedMs = now;
                break;
            default:
                ideActionDepth++;
                ideActionStartedMs = now;
                break;
        }
    }

    /** The action from {@link #actionStarted} finished. */
    public synchronized void actionFinished(@NotNull AiPlugins.ActionKind kind) {
        switch (kind) {
            case AI_COMPLETION:
                completionDepth = Math.max(0, completionDepth - 1);
                break;
            case AI_ACTION:
                aiActionDepth = Math.max(0, aiActionDepth - 1);
                break;
            default:
                ideActionDepth = Math.max(0, ideActionDepth - 1);
                break;
        }
    }

    // ---- document changes ----

    /**
     * Classifies one document change and updates agent mode.
     *
     * @param path        file path (".log" files are never AI)
     * @param oldFragment replaced text
     * @param newFragment inserted text
     * @param aiCapable   an AI plugin is installed (only then can a burst switch on agent mode)
     * @param inAiCommand the change runs inside an undoable command named after an AI tool
     *                    ({@link AiPlugins#isAiCommandName})
     */
    public synchronized @NotNull ChangeKind onDocumentChange(@Nullable String path, @NotNull CharSequence oldFragment,
                                                             @NotNull CharSequence newFragment, boolean aiCapable,
                                                             boolean inAiCommand) {
        long now = clock.getAsLong();
        boolean logFile = path != null && path.toLowerCase(Locale.ROOT).endsWith(".log");

        if (!logFile && (inAiCommand || running(aiActionDepth, aiActionStartedMs, now))) {
            enterAgentMode();
            return ChangeKind.AI_AGENT;
        }
        if (!logFile && running(completionDepth, completionStartedMs, now)) {
            return ChangeKind.AI_COMPLETION;
        }

        if (isPossibleAiInsert(newFragment) && !logFile) {
            pruneBurst(now);
            // A burst only counts when no IDE action (paste, generate, refactor…) is running: those are the user's.
            if (largeInserts.size() > BURST_THRESHOLD && aiCapable && !running(ideActionDepth, ideActionStartedMs, now)) {
                enterAgentMode();
            }
            largeInserts.addLast(now);
            return isAgentMode() ? ChangeKind.AI_AGENT : ChangeKind.OTHER;
        }

        if (isPossibleHumanEdit(oldFragment, newFragment)) {
            largeInserts.clear();
            if (agentMode) {
                humanEditsDuringAgent++;
                lastHumanEditMs = now;
            }
            return isAgentMode() ? ChangeKind.AI_AGENT : ChangeKind.HUMAN;
        }

        // Anything else (a paste, a reformat…) while the agent works cancels a pending human takeover.
        if (agentMode) {
            humanEditsDuringAgent = 0;
        }
        return isAgentMode() ? ChangeKind.AI_AGENT : ChangeKind.OTHER;
    }

    /** True while an AI agent is editing (heartbeat category "ai coding"). */
    public synchronized boolean isAgentMode() {
        if (agentMode && humanEditsDuringAgent > 1 && clock.getAsLong() - lastHumanEditMs >= HUMAN_TAKEOVER_MS) {
            agentMode = false;
            humanEditsDuringAgent = 0;
        }
        return agentMode;
    }

    /** Line changes made right now belong to AI (agent edit or accepted completion). */
    public synchronized boolean attributeToAi() {
        long now = clock.getAsLong();
        return running(completionDepth, completionStartedMs, now)
                || running(aiActionDepth, aiActionStartedMs, now)
                || isAgentMode();
    }

    /** The user switched file or saved: whatever the agent was doing, the human is back in control. */
    public synchronized void humanTookOver() {
        agentMode = false;
        humanEditsDuringAgent = 0;
        largeInserts.clear();
    }

    // ---- heuristics ----

    /** A single change of 3+ visible chars that is more than 2 lines or longer than 50 chars. */
    static boolean isPossibleAiInsert(@NotNull CharSequence newFragment) {
        String text = newFragment.toString().trim();
        if (text.length() <= 2) return false;
        int lineBreaks = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') lineBreaks++;
        }
        return lineBreaks > 2 || text.length() > 50;
    }

    /** One typed character (not a bare line break), or a deletion. */
    static boolean isPossibleHumanEdit(@NotNull CharSequence oldFragment, @NotNull CharSequence newFragment) {
        if (newFragment.length() == 0) {
            return oldFragment.length() > 0;
        }
        String raw = newFragment.toString();
        return raw.trim().length() == 1 && !raw.equals("\n") && !raw.equals("\r");
    }

    private void enterAgentMode() {
        agentMode = true;
        humanEditsDuringAgent = 0;
    }

    private void pruneBurst(long now) {
        while (!largeInserts.isEmpty() && largeInserts.peekFirst() + BURST_WINDOW_MS < now) {
            largeInserts.removeFirst();
        }
    }

    private static boolean running(int depth, long startedMs, long now) {
        return depth > 0 && now - startedMs < STALE_ACTION_MS;
    }
}
