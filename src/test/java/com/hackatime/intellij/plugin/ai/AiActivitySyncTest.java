package com.hackatime.intellij.plugin.ai;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class AiActivitySyncTest {

    @Test
    public void waitsForQuietButNotForever() {
        long now = 10_000_000L;
        // just active, last sync long ago but within the max wait: wait the full quiet time
        assertEquals(AiActivitySync.QUIET_MS, AiActivitySync.delayUntilSync(now, now, now));
        // quiet for long enough: sync now
        assertEquals(0, AiActivitySync.delayUntilSync(now - AiActivitySync.QUIET_MS, now - 1, now));
        // always busy, but the last sync was 10 min ago: sync now anyway
        assertEquals(0, AiActivitySync.delayUntilSync(now, now - AiActivitySync.MAX_WAIT_MS, now));
        // busy, last sync 9 min ago: at most 1 more minute
        assertEquals(60_000, AiActivitySync.delayUntilSync(now, now - AiActivitySync.MAX_WAIT_MS + 60_000, now));
    }
}
