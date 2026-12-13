package com.hackatime.intellij.plugin;

import org.junit.Test;

import java.time.LocalDate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class HackatimeTodayStatsTest {

    @Test
    public void formatsDurations() {
        assertEquals("0m", HackatimeTodayStats.formatDuration(0));
        assertEquals("0m", HackatimeTodayStats.formatDuration(59));
        assertEquals("45m", HackatimeTodayStats.formatDuration(45 * 60 + 10));
        assertEquals("2h 5m", HackatimeTodayStats.formatDuration(2 * 3600 + 5 * 60));
    }

    @Test
    public void parsesHackatimeSummariesResponse() {
        // Shape of GET /api/hackatime/v1/users/current/summaries (hackclub/hackatime lib/wakatime_service.rb)
        String body = "{\"data\":[{\"grand_total\":{\"total_seconds\":7500,\"hours\":2,\"minutes\":5},"
                + "\"projects\":[{\"name\":\"ZoneOut\",\"total_seconds\":2700},{\"name\":\"other\",\"total_seconds\":4800}],"
                + "\"range\":{\"date\":\"2026-11-06\"}}],\"cumulative_total\":{}}";
        HackatimeTodayStats.Snapshot snapshot = HackatimeTodayStats.parse(body, LocalDate.of(2026, 11, 6));
        assertEquals(7500L, snapshot.totalSeconds);
        assertEquals(Long.valueOf(2700), snapshot.projectSeconds.get("zoneout")); // keys are lower-cased
        assertEquals(Long.valueOf(4800), snapshot.projectSeconds.get("other"));
    }

    @Test
    public void parsesEmptyDay() {
        String body = "{\"data\":[{\"grand_total\":{\"total_seconds\":0},\"projects\":[]}]}";
        HackatimeTodayStats.Snapshot snapshot = HackatimeTodayStats.parse(body, LocalDate.now());
        assertEquals(0L, snapshot.totalSeconds);
        assertTrue(snapshot.projectSeconds.isEmpty());
    }
}
