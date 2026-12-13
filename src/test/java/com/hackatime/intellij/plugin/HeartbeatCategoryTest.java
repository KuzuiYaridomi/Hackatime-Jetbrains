package com.hackatime.intellij.plugin;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HeartbeatCategoryTest {

    @Test
    public void priorityMatchesHackatimeExtensions() {
        assertEquals("debugging", HeartbeatCategory.pick(true, true, true, true));
        assertEquals("building", HeartbeatCategory.pick(false, true, true, true));
        assertEquals("ai coding", HeartbeatCategory.pick(false, false, true, true));
        assertEquals("code reviewing", HeartbeatCategory.pick(false, false, false, true));
        assertEquals("coding", HeartbeatCategory.pick(false, false, false, false));
    }

    @Test
    public void extraHeartbeatJsonCarriesAiAndProjectFolder() {
        Heartbeat h = new Heartbeat();
        h.entity = "C:/work/app/Main.java";
        h.isWrite = false;
        h.category = "ai coding";
        h.aiLineChanges = 12;
        h.humanLineChanges = 0;
        h.projectFolder = "C:/work/app";
        List<Heartbeat> list = new ArrayList<>();
        list.add(h);

        String json = Hackatime.toJSON(new ArrayList<>(list));

        assertTrue(json, json.contains("\"ai_line_changes\":12"));
        assertTrue(json, json.contains("\"project_folder\":\"C:/work/app\""));
        assertTrue(json, json.contains("\"category\":\"ai coding\""));
        assertFalse("zero human changes are left out", json.contains("human_line_changes"));
    }

    @Test
    public void completionLineCount() {
        assertEquals(0, Hackatime.completionLineCount(""));
        assertEquals(0, Hackatime.completionLineCount("   "));
        assertEquals(1, Hackatime.completionLineCount("foo(bar)"));
        assertEquals(3, Hackatime.completionLineCount("if (x) {\n    y();\n}"));
        assertEquals(2, Hackatime.completionLineCount("a\r\nb"));
    }
}
