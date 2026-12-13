package com.hackatime.intellij.plugin.onboarding;

import com.hackatime.intellij.plugin.ConfigFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class HackatimeConfigWriter {

    public static final String HACKATIME_API_URL = "https://hackatime.hackclub.com/api/hackatime/v1";
    private static final String SETTINGS_HEADER = "[settings]";

    private final Path configPath;

    public HackatimeConfigWriter() {
        // Same file wakatime-cli reads (~/.wakatime.cfg, or $WAKATIME_HOME/.wakatime.cfg).
        this.configPath = Path.of(ConfigFile.getConfigFilePath());
    }

    public boolean isConfigured() {
        if (!Files.exists(configPath)) {
            return false;
        }

        try {
            List<String> lines = readLines(configPath);
            String apiKey = null;
            String apiUrl = null;

            boolean inSettings = false;
            for (String line : lines) {
                String trimmed = line.trim();

                if (trimmed.equalsIgnoreCase(SETTINGS_HEADER)) {
                    inSettings = true;
                    continue;
                }

                if (inSettings && isSectionHeader(trimmed) && !trimmed.equalsIgnoreCase(SETTINGS_HEADER)) {
                    break;
                }

                if (inSettings) {
                    String key = extractKey(trimmed);
                    if ("api_url".equals(key)) {
                        apiUrl = valueOf(trimmed);
                    } else if ("api_key".equals(key)) {
                        apiKey = valueOf(trimmed);
                    }
                }
            }

            return isHackatimeApiUrl(apiUrl) && apiKey != null && !apiKey.isBlank();
        } catch (IOException e) {
            return false;
        }
    }

    public void write(String apiKey) throws IOException {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("API key can't be empty.");
        }

        List<String> existingLines = Files.exists(configPath)
                ? readLines(configPath)
                : new ArrayList<>();

        // FIX: Removed stagnant hostname parameter from mergeConfig.[gemini]
        List<String> updatedLines = mergeConfig(existingLines, apiKey.trim(), getLocalHostname());
        writeAtomically(updatedLines);
    }

    /**
     * Sets these keys in [settings] and leaves every other line alone (same atomic merge as {@link #write}).
     * Used e.g. to switch off settings Hack Club doesn't allow.
     */
    public void setSettings(@NotNull Map<String, String> values) throws IOException {
        if (values.isEmpty()) {
            return;
        }
        List<String> existingLines = Files.exists(configPath)
                ? readLines(configPath)
                : new ArrayList<>();
        writeAtomically(mergeSettings(existingLines, values));
    }

    /**
     * The cfg's lines without a leading UTF-8 byte order mark (see {@link ConfigFile#stripBom}). The file is written
     * back without it; hackatime-cli reads both.
     */
    static @NotNull List<String> readLines(@NotNull Path path) throws IOException {
        List<String> lines = new ArrayList<>(Files.readAllLines(path, StandardCharsets.UTF_8));
        if (!lines.isEmpty()) {
            lines.set(0, ConfigFile.stripBom(lines.get(0)));
        }
        return lines;
    }

    /** Replaces the given keys inside [settings] (or adds them at its end, creating the section if needed). */
    static @NotNull List<String> mergeSettings(@NotNull List<String> inputLines, @NotNull Map<String, String> values) {
        List<String> output = new ArrayList<>();
        Set<String> written = new HashSet<>();
        boolean settingsSeen = false;
        boolean inSettings = false;

        for (String line : inputLines) {
            String trimmed = line.trim();
            boolean header = trimmed.startsWith("[") && trimmed.endsWith("]");
            if (header) {
                if (inSettings) {
                    appendMissing(output, values, written);
                }
                inSettings = trimmed.equalsIgnoreCase(SETTINGS_HEADER);
                settingsSeen |= inSettings;
                output.add(line);
                continue;
            }
            if (inSettings) {
                int idx = trimmed.indexOf('=');
                String key = idx < 0 ? "" : trimmed.substring(0, idx).trim();
                if (values.containsKey(key)) {
                    if (written.add(key)) {
                        output.add(key + " = " + values.get(key));
                    }
                    continue; // also drops duplicate lines of the same key
                }
            }
            output.add(line);
        }

        if (!settingsSeen) {
            if (!output.isEmpty()) {
                output.add("");
            }
            output.add(SETTINGS_HEADER);
            inSettings = true;
        }
        if (inSettings) {
            appendMissing(output, values, written);
        }
        return output;
    }

    private static void appendMissing(List<String> output, Map<String, String> values, Set<String> written) {
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (written.add(entry.getKey())) {
                output.add(entry.getKey() + " = " + entry.getValue());
            }
        }
    }

    /** Temp file + atomic move, never truncating the original (rule: never wipe the shared cfg). */
    private void writeAtomically(List<String> updatedLines) throws IOException {
        Path parent = configPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Path tempFile = Files.createTempFile(parent, ".wakatime-", ".cfg");
        try {
            Files.write(tempFile, updatedLines, StandardCharsets.UTF_8);
            try {
                Files.move(tempFile, configPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tempFile, configPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tempFile);
        }

        // ConfigFile caches the API key; without this the CLI keeps sending heartbeats with the OLD key.
        ConfigFile.invalidateCache();
    }

    /** Tolerates harmless differences such as a trailing slash or different letter case. */
    static boolean isHackatimeApiUrl(String apiUrl) {
        if (apiUrl == null) {
            return false;
        }
        String normalized = apiUrl.trim().toLowerCase(Locale.ROOT);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return HACKATIME_API_URL.equals(normalized);
    }

    private static String extractKey(String line) {
        int idx = line.indexOf('=');
        if (idx < 0) return "";
        return line.substring(0, idx).trim();
    }

    /**
     * Sets Hackatime's keys in [settings] and keeps every other line. Each of these keys is written once: a repeat in
     * the same or a second [settings] section (left by older versions when they missed a BOM header) is dropped.
     */
    static List<String> mergeConfig(List<String> inputLines, String apiKey, String hostname) {
        List<String> output = new ArrayList<>();

        boolean settingsSeen = false;
        boolean inSettings = false;
        boolean apiUrlWritten = false;
        boolean apiKeyWritten = false;
        boolean rateLimitWritten = false;
        boolean excludeUnknownWritten = false;
        boolean hostnameWritten = false;

        for (String line : inputLines) {
            String trimmed = line.trim();

            if (trimmed.equalsIgnoreCase(SETTINGS_HEADER)) {
                settingsSeen = true;
                inSettings = true;
                output.add(line);
                continue;
            }

            if (inSettings && isSectionHeader(trimmed) && !trimmed.equalsIgnoreCase(SETTINGS_HEADER)) {
                // FIX: Leaving [settings] section. Safely inject any missing keys before the
                // next section begins.[gemini]
                if (!apiUrlWritten)
                    output.add("api_url = " + HACKATIME_API_URL);
                if (!apiKeyWritten)
                    output.add("api_key = " + apiKey);
                if (!rateLimitWritten)
                    output.add("heartbeat_rate_limit_seconds = 30");
                if (!excludeUnknownWritten)
                    output.add("exclude_unknown_project = true");
                if (!hostnameWritten)
                    output.add("hostname = " + hostname);

                apiUrlWritten = apiKeyWritten = rateLimitWritten = excludeUnknownWritten = hostnameWritten = true;
                inSettings = false;
                output.add(line);
                continue;
            }

            if (inSettings) {
                String key = extractKey(trimmed);

                if ("api_url".equals(key)) {
                    if (!apiUrlWritten)
                        output.add("api_url = " + HACKATIME_API_URL);
                    apiUrlWritten = true;
                    continue;
                }

                if ("api_key".equals(key)) {
                    if (!apiKeyWritten)
                        output.add("api_key = " + apiKey);
                    apiKeyWritten = true;
                    continue;
                }

                // FIX: Check for existing rate limit and update it, rather than blindly
                // appending.[gemini]
                if ("heartbeat_rate_limit_seconds".equals(key)) {
                    if (!rateLimitWritten)
                        output.add("heartbeat_rate_limit_seconds = 30");
                    rateLimitWritten = true;
                    continue;
                }

                if ("exclude_unknown_project".equals(key)) {
                    if (!excludeUnknownWritten)
                        output.add("exclude_unknown_project = true");
                    excludeUnknownWritten = true;
                    continue;
                }

                if ("hostname".equals(key)) {
                    if (!hostnameWritten)
                        output.add("hostname = " + hostname);
                    hostnameWritten = true;
                    continue;
                }

            }

            output.add(line);
        }

        // FIX: Handle EOF safely if [settings] was the last or only block in the
        // file.[gemini]
        if (!settingsSeen) {
            output.add("");
            output.add(SETTINGS_HEADER);
            inSettings = true;
        }

        if (inSettings) {
            if (!apiUrlWritten)
                output.add("api_url = " + HACKATIME_API_URL);
            if (!apiKeyWritten)
                output.add("api_key = " + apiKey);
            if (!rateLimitWritten)
                output.add("heartbeat_rate_limit_seconds = 30");
            if (!excludeUnknownWritten)
                output.add("exclude_unknown_project = true");
            if (!hostnameWritten)
                output.add("hostname = " + hostname);
        }
        return output;
    }

    private static boolean isSectionHeader(String trimmed) {
        return trimmed.startsWith("[") && trimmed.endsWith("]");
    }

    private String getLocalHostname() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown-ide-host";
        }
    }

    private String valueOf(String line) {
        int idx = line.indexOf('=');
        if (idx < 0) {
            return "";
        }
        return line.substring(idx + 1).trim();
    }
}
