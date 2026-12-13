package com.hackatime.intellij.plugin.onboarding;

import com.hackatime.intellij.plugin.ConfigFile;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HackatimeConfigWriterTest {

    @Test
    public void acceptsHackatimeApiUrlVariants() {
        assertTrue(HackatimeConfigWriter.isHackatimeApiUrl("https://hackatime.hackclub.com/api/hackatime/v1"));
        assertTrue(HackatimeConfigWriter.isHackatimeApiUrl("https://hackatime.hackclub.com/api/hackatime/v1/"));
        assertTrue(HackatimeConfigWriter.isHackatimeApiUrl("  HTTPS://Hackatime.Hackclub.com/api/hackatime/v1  "));
    }

    @Test
    public void mergeSettingsReplacesKeysAndKeepsEverythingElse() {
        List<String> input = List.of(
                "[settings]",
                "api_key = abc",
                "hide_file_names = true",
                "debug = false",
                "",
                "[projectmap]",
                "foo = bar");
        Map<String, String> values = new LinkedHashMap<>();
        values.put("hide_file_names", "false");
        values.put("hide_project_names", "false");

        List<String> out = HackatimeConfigWriter.mergeSettings(input, values);

        assertEquals(List.of(
                "[settings]",
                "api_key = abc",
                "hide_file_names = false",
                "debug = false",
                "",
                "hide_project_names = false",
                "[projectmap]",
                "foo = bar"), out);
    }

    @Test
    public void mergeSettingsCreatesTheSection() {
        List<String> out = HackatimeConfigWriter.mergeSettings(List.of("[other]", "x = 1"),
                Map.of("hide_file_names", "false"));
        assertEquals(List.of("[other]", "x = 1", "", "[settings]", "hide_file_names = false"), out);
    }

    @Test
    public void mergeSettingsDropsDuplicateKeys() {
        List<String> out = HackatimeConfigWriter.mergeSettings(
                List.of("[settings]", "hide_file_names = true", "hide_file_names = yes"),
                Map.of("hide_file_names", "false"));
        assertEquals(List.of("[settings]", "hide_file_names = false"), out);
    }

    @Test
    public void rejectsOtherApiUrls() {
        assertFalse(HackatimeConfigWriter.isHackatimeApiUrl(null));
        assertFalse(HackatimeConfigWriter.isHackatimeApiUrl(""));
        assertFalse(HackatimeConfigWriter.isHackatimeApiUrl("https://api.wakatime.com/api/v1"));
        assertFalse(HackatimeConfigWriter.isHackatimeApiUrl("http://hackatime.hackclub.com/api/hackatime/v1"));
    }
    @Test
    public void byteOrderMarkIsStripped() throws IOException {
        assertEquals("[settings]", ConfigFile.stripBom("\uFEFF[settings]"));
        assertEquals("[settings]", ConfigFile.stripBom("[settings]"));
        Path cfg = Files.createTempFile("hackatime-bom", ".cfg");
        try {
            Files.write(cfg, "\uFEFF[settings]\napi_key = old\n".getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of("[settings]", "api_key = old"), HackatimeConfigWriter.readLines(cfg));
        } finally {
            Files.deleteIfExists(cfg);
        }
    }

    /** A cfg from older versions: BOM header missed, so a second [settings] section was appended. */
    @Test
    public void mergeConfigDropsRepeatedHackatimeKeys() {
        List<String> input = List.of(
                "[settings]",
                "api_url = https://hackatime.hackclub.com/api/hackatime/v1",
                "api_key = old",
                "heartbeat_rate_limit_seconds = 30",
                "",
                "[settings]",
                "api_url = https://hackatime.hackclub.com/api/hackatime/v1",
                "api_key = old",
                "heartbeat_rate_limit_seconds = 30",
                "exclude_unknown_project = true",
                "hostname = box",
                "debug = true");

        List<String> out = HackatimeConfigWriter.mergeConfig(input, "new", "box");

        assertEquals(List.of(
                "[settings]",
                "api_url = https://hackatime.hackclub.com/api/hackatime/v1",
                "api_key = new",
                "heartbeat_rate_limit_seconds = 30",
                "",
                "[settings]",
                "exclude_unknown_project = true",
                "hostname = box",
                "debug = true"), out);
    }
}
