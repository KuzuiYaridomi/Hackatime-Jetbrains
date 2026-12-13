/* ==========================================================
File:        ConfigFile.java
Description: Read and write settings from the INI config file.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

public class ConfigFile {
    private static final String fileName = ".wakatime.cfg";
    private static final String internalFileName = "wakatime-internal.cfg";
    private static final String defaultDashboardUrl = "https://hackatime.hackclub.com";
    private static String cachedHomeFolder = null;
    private static String _api_key = "";
    /** When "no API key" was last read from disk (0 = not cached). Re-read after {@link #EMPTY_KEY_RECHECK_MS}. */
    private static volatile long _empty_key_checked_at = 0;
    private static final long EMPTY_KEY_RECHECK_MS = 30_000;
    private static String _dashboard_url = "";
    private static boolean _usingVaultCmd = false;

    private static String getConfigFilePath(boolean internal) {
        if (ConfigFile.cachedHomeFolder == null) {
            String wakatimeHome = System.getenv("WAKATIME_HOME");
            if (wakatimeHome != null && !wakatimeHome.trim().isEmpty()) {
                File folder = new File(wakatimeHome.trim());
                ConfigFile.cachedHomeFolder = folder.getAbsolutePath();
                Hackatime.log.debug("Using $WAKATIME_HOME for config folder: " + ConfigFile.cachedHomeFolder);
                if (internal) {
                    return new File(new File(ConfigFile.cachedHomeFolder, ".wakatime"), internalFileName).getAbsolutePath();
                }
                return new File(ConfigFile.cachedHomeFolder, fileName).getAbsolutePath();
            }
            ConfigFile.cachedHomeFolder = new File(System.getProperty("user.home")).getAbsolutePath();
            Hackatime.log.debug("Using $HOME for config folder: " + ConfigFile.cachedHomeFolder);
        }
        if (internal) {
            return new File(new File(ConfigFile.cachedHomeFolder, ".wakatime"), internalFileName).getAbsolutePath();
        }
        return new File(ConfigFile.cachedHomeFolder, fileName).getAbsolutePath();
    }

    /** UTF-8 byte order mark. Windows tools (PowerShell 5 {@code Out-File}, Notepad) put it at the start of the cfg. */
    private static final char BOM = '\uFEFF';

    /**
     * Drops a leading byte order mark. {@code String.trim()} keeps it, so without this "\uFEFF[settings]" isn't seen as
     * a section header: the API key is "missing" and a login appends a second [settings] section.
     */
    public static String stripBom(String line) {
        return line != null && !line.isEmpty() && line.charAt(0) == BOM ? line.substring(1) : line;
    }

    private static BufferedReader openUtf8(String file) throws FileNotFoundException {
        return new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8));
    }

    public static String get(String section, String key, boolean internal) {
        String file = ConfigFile.getConfigFilePath(internal);
        String val = null;
        try {
            BufferedReader br = openUtf8(file);
            String currentSection = "";
            try {
                String line = stripBom(br.readLine());
                while (line != null) {
                    if (line.trim().startsWith("[") && line.trim().endsWith("]")) {
                        currentSection = line.trim().substring(1, line.trim().length() - 1).toLowerCase();
                    } else {
                        if (section.toLowerCase().equals(currentSection)) {
                            String[] parts = line.split("=", 2);
                            if (parts.length == 2 && parts[0].trim().equals(key)) {
                                val = parts[1].trim();
                                br.close();
                                return removeNulls(val);
                            }
                        }
                    }
                    line = br.readLine();
                }
            } catch (Exception e) {
                e.printStackTrace();
            } finally {
                try {
                    br.close();
                } catch (IOException e) {
                    e.printStackTrace();
                }
            }
        } catch (FileNotFoundException e1) { /* ignored */ }
        return removeNulls(val);
    }

    /**
     * Sets one key and keeps every other line. The file is read completely first (nothing is written if that fails)
     * and replaced atomically through a temp file, so a crash or read error can't leave it truncated (KI-58).
     */
    public static void set(String section, String key, boolean internal, String val) {
        key = removeNulls(key);
        val = removeNulls(val);
        String sectionName = section.toLowerCase();
        Path path = Paths.get(ConfigFile.getConfigFilePath(internal));

        List<String> lines;
        try {
            lines = Files.exists(path) ? new ArrayList<>(Files.readAllLines(path, StandardCharsets.UTF_8)) : new ArrayList<>();
        } catch (IOException e) {
            Hackatime.log.warn("Not writing " + path + ", couldn't read it first: " + e.getMessage());
            return;
        }
        if (!lines.isEmpty()) {
            lines.set(0, stripBom(lines.get(0)));
        }

        List<String> output = new ArrayList<>();
        String currentSection = "";
        boolean found = false;
        for (String rawLine : lines) {
            String line = removeNulls(rawLine);
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                if (sectionName.equals(currentSection) && !found) {
                    output.add(key + " = " + val);
                    found = true;
                }
                currentSection = trimmed.substring(1, trimmed.length() - 1).toLowerCase();
                output.add(line);
            } else if (sectionName.equals(currentSection) && line.split("=", 2)[0].trim().equals(key)) {
                if (!found) {
                    output.add(key + " = " + val);
                    found = true;
                }
            } else {
                output.add(line);
            }
        }
        if (!found) {
            if (!sectionName.equals(currentSection)) {
                output.add("[" + sectionName + "]");
            }
            output.add(key + " = " + val);
        }

        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temp = Files.createTempFile(parent, ".wakatime-", ".cfg");
            try {
                Files.write(temp, output, StandardCharsets.UTF_8);
                try {
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
            if (!internal) {
                invalidateCache();
            }
        } catch (IOException e) {
            Hackatime.log.warn("Couldn't write " + path + ": " + e.getMessage());
        }
    }

    public static String getApiKey() {
        if (ConfigFile._usingVaultCmd) {
            return "";
        }
        if (!ConfigFile._api_key.isEmpty()) {
            return ConfigFile._api_key;
        }
        if (ConfigFile._empty_key_checked_at != 0
                && System.currentTimeMillis() - ConfigFile._empty_key_checked_at < EMPTY_KEY_RECHECK_MS) {
            return "";
        }

        String apiKey = get("settings", "api_key", false);
        if (apiKey == null) {
            String vaultCmd = get("settings", "api_key_vault_cmd", false);
            if (vaultCmd != null && !vaultCmd.trim().equals("")) {
                ConfigFile._usingVaultCmd = true;
                return "";
            }
            apiKey = "";
        }

        ConfigFile._api_key = apiKey;
        // Remember "no key" for a short while: the status bar asks on every repaint, and re-reading the file each
        // time is EDT I/O (KI-60). Not forever, so a login made from another editor is still picked up.
        ConfigFile._empty_key_checked_at = apiKey.isEmpty() ? System.currentTimeMillis() : 0;
        return apiKey;
    }

    public static boolean usingVaultCmd() {
        return ConfigFile._usingVaultCmd;
    }

    /**
     * Absolute path of the user's ~/.wakatime.cfg (respects $WAKATIME_HOME, exactly like wakatime-cli does).
     * Anything that reads or writes the config file must use this path.
     */
    public static String getConfigFilePath() {
        return getConfigFilePath(false);
    }

    /**
     * Forget cached values so the next read comes from disk. Must be called after the config file is written
     * by anything other than {@link #set}, otherwise heartbeats keep using the old API key.
     */
    public static void invalidateCache() {
        ConfigFile._api_key = "";
        ConfigFile._empty_key_checked_at = 0;
        ConfigFile._dashboard_url = "";
        ConfigFile._usingVaultCmd = false;
    }

    public static String getDashboardUrl() {
        if (!ConfigFile._dashboard_url.equals("")) {
            return ConfigFile._dashboard_url;
        }

        String apiUrl = get("settings", "api_url", false);
        if (apiUrl == null) {
            ConfigFile._dashboard_url = ConfigFile.defaultDashboardUrl;
        } else {
            ConfigFile._dashboard_url = convertApiUrlToDashboardUrl(apiUrl);
        }
        return ConfigFile._dashboard_url;
    }

    private static String convertApiUrlToDashboardUrl(String apiUrl) {
        int apiIndex = apiUrl.indexOf("/api");
        if (apiIndex == -1) {
            return defaultDashboardUrl;
        }
        return apiUrl.substring(0, apiIndex);
    }

    private static String removeNulls(String s) {
        if (s == null) return null;
        return s.replace("\0", "");
    }

}
