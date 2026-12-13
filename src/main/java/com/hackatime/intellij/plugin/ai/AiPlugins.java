package com.hackatime.intellij.plugin.ai;

import com.intellij.ide.plugins.PluginManager;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.extensions.PluginId;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Knows which plugins and actions are AI. The lists are heuristics (see known-issues.md). When you add a plugin,
 * add both its plugin id and the package its action classes live in.
 */
public final class AiPlugins {

    public enum ActionKind {
        /** Accepting an inline AI completion: AI lines, category stays "coding". */
        AI_COMPLETION,
        /** Any other action of an AI plugin (apply/insert from a chat, agent actions): "ai coding". */
        AI_ACTION,
        /** A normal IDE action (paste, generate, refactor…): the user's own work. */
        IDE_ACTION
    }

    /** Plugins that can write code on their own (used to gate the burst heuristic). */
    static final List<String> AI_PLUGIN_IDS = List.of(
            "com.intellij.ml.llm",                                  // JetBrains AI Assistant
            "org.jetbrains.junie",                                  // Junie
            "com.github.copilot",                                   // GitHub Copilot
            "com.codeium.intellij",                                 // Windsurf / Codeium
            "com.tabnine.TabNine",                                  // Tabnine
            "com.sourcegraph.jetbrains",                            // Cody
            "com.github.continuedev.continueintellijextension",     // Continue
            "com.anthropic.code.plugin",                            // Claude Code
            "com.supermaven.intellij",                              // Supermaven
            "amazon.q",                                             // Amazon Q
            "com.google.tools.ij.aiplugin"                          // Gemini Code Assist
    );

    /** Packages of AI plugins' action classes. */
    static final List<String> AI_CLASS_PREFIXES = List.of(
            "com.intellij.ml.llm.",
            "org.jetbrains.junie.",
            "com.intellij.junie.",
            "com.github.copilot.",
            "com.codeium.",
            "com.tabnine.",
            "com.sourcegraph.",
            "com.github.continuedev.",
            "com.anthropic.",
            "com.supermaven.",
            "software.aws.toolkits.jetbrains.services.amazonq.",
            "com.google.tools.ij.aiplugin."
    );

    /** Action ids that accept an inline completion (platform inline completion API + Copilot's own). */
    static final Set<String> COMPLETION_ACTION_IDS = Set.of(
            "InsertInlineCompletionAction",
            "InsertInlineCompletionWordAction",
            "InsertInlineCompletionLineAction",
            "copilot.applyInlays",
            "copilot.applyInlaysNextWord",
            "copilot.applyInlaysNextLine"
    );

    /** Plugin id of the official WakaTime plugin (tracking twice if both are enabled). */
    public static final String WAKATIME_PLUGIN_ID = "com.wakatime.intellij.plugin";

    private static final long CAPABILITY_RECHECK_MS = 5 * 60_000;
    private static volatile boolean aiCapable = false;
    private static volatile long aiCapableCheckedMs = 0;

    private AiPlugins() {
    }

    /** Classifies an action by its id and implementation class. Pure, unit-tested. */
    public static @NotNull ActionKind classify(@Nullable String actionId, @NotNull String className) {
        if (actionId != null && COMPLETION_ACTION_IDS.contains(actionId)) {
            return ActionKind.AI_COMPLETION;
        }
        String lowerClass = className.toLowerCase(Locale.ROOT);
        String lowerId = actionId == null ? "" : actionId.toLowerCase(Locale.ROOT);
        boolean inlineAccept = (lowerClass.contains("inlinecompletion") || lowerClass.contains("inlay")
                || lowerId.contains("inlinecompletion") || lowerId.contains("inlay"))
                && (containsAny(lowerClass, "insert", "accept", "apply") || containsAny(lowerId, "insert", "accept", "apply"));
        boolean fromAiPlugin = false;
        for (String prefix : AI_CLASS_PREFIXES) {
            if (className.startsWith(prefix)) {
                fromAiPlugin = true;
                break;
            }
        }
        if (inlineAccept && (fromAiPlugin || className.startsWith("com.intellij.codeInsight.inline.completion."))) {
            return ActionKind.AI_COMPLETION;
        }
        return fromAiPlugin ? ActionKind.AI_ACTION : ActionKind.IDE_ACTION;
    }

    /**
     * Names (lowercase) of AI tools as they appear in undoable command names, e.g. an agent applying its edits inside
     * a command called "Junie: apply changes". Heuristic, see KI-45/KI-68: confirm with the debug log.
     */
    static final List<String> AI_COMMAND_KEYWORDS = List.of(
            "junie", "ai assistant", "copilot", "claude", "codeium", "windsurf", "cody", "gemini",
            "tabnine", "amazon q", "supermaven");

    /** True when an undoable command's name says an AI tool made the change. Pure, unit-tested. */
    public static boolean isAiCommandName(@Nullable String commandName) {
        if (commandName == null || commandName.isBlank()) {
            return false;
        }
        String lower = commandName.toLowerCase(Locale.ROOT);
        for (String keyword : AI_COMMAND_KEYWORDS) {
            if (containsWord(lower, keyword)) {
                return true;
            }
        }
        return false;
    }

    /** {@code keyword} appears in {@code text} and isn't part of a longer word ("cody" ≠ "codyssey"). */
    private static boolean containsWord(String text, String keyword) {
        int from = 0;
        while (true) {
            int at = text.indexOf(keyword, from);
            if (at < 0) return false;
            int end = at + keyword.length();
            boolean startOk = at == 0 || !Character.isLetterOrDigit(text.charAt(at - 1));
            boolean endOk = end == text.length() || !Character.isLetterOrDigit(text.charAt(end));
            if (startOk && endOk) return true;
            from = at + 1;
        }
    }

    /** True when at least one AI coding plugin is installed and enabled (re-checked every 5 minutes). */
    public static boolean hasAiCapabilities() {
        long now = System.currentTimeMillis();
        if (now - aiCapableCheckedMs > CAPABILITY_RECHECK_MS) {
            boolean found = false;
            for (String id : AI_PLUGIN_IDS) {
                if (isEnabled(id)) {
                    found = true;
                    break;
                }
            }
            aiCapable = found;
            aiCapableCheckedMs = now;
        }
        return aiCapable;
    }

    /**
     * True when the plugin with this id is installed and enabled. Only uses lookups that are public API on every
     * supported IDE: {@code PluginManager.findEnabledPlugin} / {@code getPlugin} are internal in 2026.3 (D36).
     */
    public static boolean isEnabled(@NotNull String pluginId) {
        try {
            PluginId id = PluginId.getId(pluginId);
            return PluginManager.isPluginInstalled(id) && !PluginManagerCore.isDisabled(id);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) return true;
        }
        return false;
    }
}
