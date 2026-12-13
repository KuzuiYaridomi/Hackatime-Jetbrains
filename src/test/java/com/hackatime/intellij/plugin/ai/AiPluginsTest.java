package com.hackatime.intellij.plugin.ai;

import com.hackatime.intellij.plugin.ai.AiPlugins.ActionKind;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AiPluginsTest {

    @Test
    public void platformInlineCompletionAcceptIsAiCompletion() {
        assertEquals(ActionKind.AI_COMPLETION, AiPlugins.classify("InsertInlineCompletionAction",
                "com.intellij.codeInsight.inline.completion.InsertInlineCompletionAction"));
    }

    @Test
    public void copilotAcceptIsAiCompletion() {
        assertEquals(ActionKind.AI_COMPLETION, AiPlugins.classify("copilot.applyInlays",
                "com.github.copilot.actions.CopilotApplyInlaysAction"));
        assertEquals(ActionKind.AI_COMPLETION, AiPlugins.classify(null,
                "com.github.copilot.editor.AcceptInlayAction"));
    }

    @Test
    public void otherAiPluginActionsAreAiActions() {
        assertEquals(ActionKind.AI_ACTION, AiPlugins.classify("AIAssistant.ApplyCode",
                "com.intellij.ml.llm.chat.ApplySnippetAction"));
    }

    @Test
    public void normalIdeActionsAreIdeActions() {
        assertEquals(ActionKind.IDE_ACTION, AiPlugins.classify("EditorPaste",
                "com.intellij.openapi.editor.actions.PasteAction"));
        assertEquals(ActionKind.IDE_ACTION, AiPlugins.classify("ToggleInlayHintsGloballyAction",
                "com.intellij.codeInsight.hints.ToggleInlayHintsGloballyAction"));
    }
    @Test
    public void aiCommandNames() {
        assertTrue(AiPlugins.isAiCommandName("Junie: Apply Changes"));
        assertTrue(AiPlugins.isAiCommandName("AI Assistant: insert snippet"));
        assertTrue(AiPlugins.isAiCommandName("Claude edit"));
        assertFalse(AiPlugins.isAiCommandName("Typing"));
        assertFalse(AiPlugins.isAiCommandName("Reformat Code"));
        assertFalse(AiPlugins.isAiCommandName("Rename codyssey")); // not the word "cody"
        assertFalse(AiPlugins.isAiCommandName(null));
        assertFalse(AiPlugins.isAiCommandName("  "));
    }
}
