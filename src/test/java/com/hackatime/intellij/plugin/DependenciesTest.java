package com.hackatime.intellij.plugin;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DependenciesTest {

    @Test
    public void tagNameIsParsedWithGson() {
        assertEquals("v3.0.0", Dependencies.parseTagName("{\"url\":\"x\",\"tag_name\":\"v3.0.0\",\"name\":\"v3.0.0\"}"));
        assertNull(Dependencies.parseTagName("{\"message\":\"API rate limit exceeded\"}"));
        assertNull(Dependencies.parseTagName("not json"));
        assertNull(Dependencies.parseTagName(""));
        assertNull(Dependencies.parseTagName(null));
    }

    @Test
    public void updateCheckIsSkippedForFourHours() {
        long now = 1_800_000_000L;
        assertTrue(Dependencies.recentlyChecked(Long.toString(now - 60), now));
        assertTrue(Dependencies.recentlyChecked("1799999000.1234", now));
        assertFalse(Dependencies.recentlyChecked(Long.toString(now - 5 * 3600), now));
        assertFalse(Dependencies.recentlyChecked("true", now)); // the old, broken value
        assertFalse(Dependencies.recentlyChecked(null, now));
        assertFalse(Dependencies.recentlyChecked(Long.toString(now + 3600), now)); // clock went back
    }
}
