package com.hackatime.intellij.plugin.ai;

import com.hackatime.intellij.plugin.ai.AiActivityDetector.ChangeKind;
import com.hackatime.intellij.plugin.ai.AiPlugins.ActionKind;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AiActivityDetectorTest {

    private static final String BLOCK = "public void run() {\n    doSomething();\n    doMore();\n    andMore();\n}\n";

    private final AtomicLong now = new AtomicLong(1_000_000);
    private final AiActivityDetector detector = new AiActivityDetector(now::get);

    private ChangeKind insert(String text, boolean aiCapable) {
        return detector.onDocumentChange("/p/Main.java", "", text, aiCapable, false);
    }

    private void burst(int count, boolean aiCapable) {
        for (int i = 0; i < count; i++) {
            insert(BLOCK, aiCapable);
            now.addAndGet(50);
        }
    }

    @Test
    public void typingIsHuman() {
        assertEquals(ChangeKind.HUMAN, insert("a", true));
        assertEquals(ChangeKind.HUMAN, detector.onDocumentChange("/p/Main.java", "a", "", true, false));
        assertFalse(detector.isAgentMode());
        assertFalse(detector.attributeToAi());
    }

    @Test
    public void burstOfLargeInsertsSwitchesOnAgentMode() {
        burst(4, true);
        assertFalse("four inserts are not enough", detector.isAgentMode());
        insert(BLOCK, true);
        assertTrue(detector.isAgentMode());
        assertTrue(detector.attributeToAi());
    }

    @Test
    public void burstNeedsAnAiPlugin() {
        burst(10, false);
        assertFalse(detector.isAgentMode());
    }

    @Test
    public void slowLargeInsertsAreNotABurst() {
        for (int i = 0; i < 10; i++) {
            insert(BLOCK, true);
            now.addAndGet(600);
        }
        assertFalse(detector.isAgentMode());
    }

    @Test
    public void burstDuringAnIdeActionIsTheUsers() {
        detector.actionStarted(ActionKind.IDE_ACTION); // e.g. Generate → Getters and Setters
        burst(10, true);
        detector.actionFinished(ActionKind.IDE_ACTION);
        assertFalse(detector.isAgentMode());
    }

    @Test
    public void logFilesAreNeverAi() {
        for (int i = 0; i < 10; i++) {
            detector.onDocumentChange("/p/build.log", "", BLOCK, true, false);
            now.addAndGet(10);
        }
        assertFalse(detector.isAgentMode());
    }

    @Test
    public void humanTypingEndsAgentModeAfterAPause() {
        burst(5, true);
        assertTrue(detector.isAgentMode());
        insert("x", true);
        insert("y", true);
        assertTrue("still within the takeover pause", detector.isAgentMode());
        now.addAndGet(AiActivityDetector.HUMAN_TAKEOVER_MS);
        assertFalse(detector.isAgentMode());
    }

    @Test
    public void oneStrayKeyDoesNotEndAgentMode() {
        burst(5, true);
        insert("x", true);
        now.addAndGet(5_000);
        assertTrue(detector.isAgentMode());
    }

    @Test
    public void humanTookOverEndsAgentMode() {
        burst(5, true);
        detector.humanTookOver();
        assertFalse(detector.isAgentMode());
    }

    @Test
    public void acceptedCompletionIsAiLinesButNotAgentMode() {
        detector.actionStarted(ActionKind.AI_COMPLETION);
        assertEquals(ChangeKind.AI_COMPLETION, insert(BLOCK, true));
        assertTrue(detector.attributeToAi());
        detector.actionFinished(ActionKind.AI_COMPLETION);
        assertFalse(detector.isAgentMode());
        assertFalse(detector.attributeToAi());
    }

    @Test
    public void aiPluginActionIsAgentMode() {
        detector.actionStarted(ActionKind.AI_ACTION);
        assertEquals(ChangeKind.AI_AGENT, insert("x", true));
        detector.actionFinished(ActionKind.AI_ACTION);
        assertTrue(detector.isAgentMode());
    }

    @Test
    public void staleActionStopsCounting() {
        detector.actionStarted(ActionKind.AI_COMPLETION); // never finished
        now.addAndGet(AiActivityDetector.STALE_ACTION_MS + 1);
        assertEquals(ChangeKind.HUMAN, insert("a", true));
    }

    @Test
    public void insertHeuristics() {
        assertFalse(AiActivityDetector.isPossibleAiInsert("ab"));
        assertFalse(AiActivityDetector.isPossibleAiInsert("short line"));
        assertTrue(AiActivityDetector.isPossibleAiInsert("a\nb\nc\nd"));
        assertTrue(AiActivityDetector.isPossibleAiInsert("x".repeat(51)));
        assertTrue(AiActivityDetector.isPossibleHumanEdit("", "a"));
        assertTrue(AiActivityDetector.isPossibleHumanEdit("abc", ""));
        assertFalse(AiActivityDetector.isPossibleHumanEdit("", "\n"));
        assertFalse(AiActivityDetector.isPossibleHumanEdit("", "ab"));
    }
    @Test
    public void changeInsideAiCommandIsAgentMode() {
        AiActivityDetector fresh = new AiActivityDetector(now::get);
        assertEquals(ChangeKind.OTHER, fresh.onDocumentChange("/p/app.log", "", BLOCK, true, true));
        assertFalse("log files are never AI", fresh.isAgentMode());

        assertEquals(ChangeKind.AI_AGENT, detector.onDocumentChange("/p/Main.java", "", "x", true, true));
        assertTrue(detector.isAgentMode());
    }

    @Test
    public void projectsDoNotShareAgentMode() {
        AiActivityDetector agentWindow = AiActivityDetector.forKey("project-with-agent");
        AiActivityDetector otherWindow = AiActivityDetector.forKey("project-typing");
        agentWindow.actionStarted(ActionKind.AI_ACTION);
        agentWindow.onDocumentChange("/agent/Main.java", "", BLOCK, true, false);
        agentWindow.actionFinished(ActionKind.AI_ACTION);

        assertTrue(agentWindow.isAgentMode());
        assertFalse("an agent in another window must not label this window's typing", otherWindow.isAgentMode());
        assertEquals(ChangeKind.HUMAN, otherWindow.onDocumentChange("/typing/App.kt", "", "a", true, false));
        assertFalse(otherWindow.attributeToAi());
        assertTrue(AiActivityDetector.forKey("project-with-agent") == agentWindow);
    }
}
