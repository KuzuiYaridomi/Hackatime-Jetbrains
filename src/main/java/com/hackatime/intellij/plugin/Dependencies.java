/* ==========================================================
File:        Dependencies.java
Description: Manages plugin dependencies.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.Authenticator;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.PasswordAuthentication;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

class Response {
    public int statusCode;
    public String body;
    public String lastModified;

    public Response(int statusCode, String body, @Nullable String lastModified) {
        this.statusCode = statusCode;
        this.body = body;
        this.lastModified = lastModified;
    }
}

public class Dependencies {

    private static String resourcesLocation = null;
    /** hackatime-cli: Hack Club's fork of wakatime-cli, the same CLI vscode-hackatime uses (D46). */
    private static final String githubReleasesUrl = "https://api.github.com/repos/hackclub/hackatime-cli/releases/latest";
    private static final String githubDownloadUrl = "https://github.com/hackclub/hackatime-cli/releases/latest/download";
    private static final long CLI_PROBE_TIMEOUT_SECONDS = 5;
    private static final long UPDATE_CHECK_INTERVAL_SECONDS = 4 * 3600;
    /** {@link #cliSupportsFlag} results, keyed by binary + "\n" + flag. */
    private static final Map<String, Boolean> FLAG_SUPPORT = new ConcurrentHashMap<>();

    public static String getResourcesLocation() {
        if (Dependencies.resourcesLocation != null) return Dependencies.resourcesLocation;

        String wakatimeHome = System.getenv("WAKATIME_HOME");
        if (wakatimeHome != null && !wakatimeHome.trim().isEmpty()) {
            File resourcesFolder = new File(wakatimeHome.trim());
            Dependencies.resourcesLocation = resourcesFolder.getAbsolutePath();
            Hackatime.log.debug("Using $WAKATIME_HOME for resources folder: " + Dependencies.resourcesLocation);
            return Dependencies.resourcesLocation;
        }

        if (isWindows()) {
            File windowsHome = new File(System.getenv("USERPROFILE"));
            File resourcesFolder = new File(windowsHome, ".wakatime");
            Dependencies.resourcesLocation = resourcesFolder.getAbsolutePath();
            return Dependencies.resourcesLocation;
        }

        File userHomeDir = new File(System.getProperty("user.home"));
        File resourcesFolder = new File(userHomeDir, ".wakatime");
        Dependencies.resourcesLocation = resourcesFolder.getAbsolutePath();
        return Dependencies.resourcesLocation;
    }

    public static boolean isCLIInstalled() {
        File cli = new File(Dependencies.getCLILocation());
        return cli.exists();
    }

    /** True when a custom CLI is configured with $WAKATIME_CLI_LOCATION (we never replace that one). */
    static boolean usingCustomCli() {
        String custom = System.getenv("WAKATIME_CLI_LOCATION");
        return custom != null && !custom.trim().isEmpty() && new File(custom.trim()).exists();
    }

    public static boolean isCLIOld() {
        if (!Dependencies.isCLIInstalled()) {
            return false;
        }
        try {
            ProcessBuilder builder = new ProcessBuilder(Dependencies.getCLILocation(), "--version")
                    .redirectErrorStream(true);
            Process p = builder.start();
            String output;
            try (InputStream in = p.getInputStream()) {
                output = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
            }
            if (!p.waitFor(CLI_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroy();
                return true;
            }
            Hackatime.log.debug("hackatime-cli local version output: \"" + output + "\"");
            Hackatime.log.debug("hackatime-cli local version exit code: " + p.exitValue());

            if (p.exitValue() != 0) return true;

            // never replace a CLI that was built from source
            if (output.equals("<local-build>")) {
                return false;
            }

            long now = System.currentTimeMillis() / 1000;
            String accessed = ConfigFile.get("internal", "hackatime_cli_version_last_accessed", true);
            if (recentlyChecked(accessed, now)) {
                Hackatime.log.debug("Skip checking for hackatime-cli updates: checked less than 4 hours ago");
                return false;
            }

            String latest = latestCliVersion();
            Hackatime.log.debug("Latest hackatime-cli version: " + latest);
            // Unknown (offline, rate limited…): keep the CLI we have instead of re-downloading on every start.
            if (latest == null) return false;
            return !output.equals(latest);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            Hackatime.warnException(e);
        }
        return true;
    }

    /** The last update check (seconds since epoch, as stored in the internal cfg) was less than 4 hours ago. */
    static boolean recentlyChecked(@Nullable String lastAccessed, long nowSeconds) {
        if (lastAccessed == null || lastAccessed.trim().isEmpty()) {
            return false;
        }
        try {
            long last = new BigDecimal(lastAccessed.trim()).longValue();
            return last <= nowSeconds && nowSeconds - last < UPDATE_CHECK_INTERVAL_SECONDS;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** {@code tag_name} of a GitHub "latest release" JSON body, or null. */
    @Nullable
    static String parseTagName(@Nullable String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject()) return null;
            JsonElement tag = root.getAsJsonObject().get("tag_name");
            if (tag == null || !tag.isJsonPrimitive()) return null;
            String value = tag.getAsString().trim();
            return value.isEmpty() ? null : value;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Latest hackatime-cli release tag (e.g. {@code v3.0.0}), or null when it can't be found out right now. */
    @Nullable
    public static String latestCliVersion() {
        try {
            String cached = ConfigFile.get("internal", "hackatime_cli_version", true);
            Response resp = getUrlAsString(githubReleasesUrl,
                    cached == null ? null : ConfigFile.get("internal", "hackatime_cli_version_last_modified", true),
                    true);
            String now = Long.toString(System.currentTimeMillis() / 1000);
            if (resp == null) {
                // 304 Not Modified: the release we saw last time is still the latest one.
                if (cached != null && !cached.trim().isEmpty()) {
                    ConfigFile.set("internal", "hackatime_cli_version_last_accessed", true, now);
                    return cached.trim();
                }
                return null;
            }
            if (resp.statusCode != 200) {
                return null;
            }
            String version = parseTagName(resp.body);
            if (version == null) {
                return null;
            }
            if (resp.lastModified != null) {
                ConfigFile.set("internal", "hackatime_cli_version_last_modified", true, resp.lastModified);
            }
            ConfigFile.set("internal", "hackatime_cli_version", true, version);
            ConfigFile.set("internal", "hackatime_cli_version_last_accessed", true, now);
            return version;
        } catch (Exception e) {
            Hackatime.log.warn(e);
        }
        return null;
    }

    public static String getCLILocation() {
        if (usingCustomCli()) {
            String custom = System.getenv("WAKATIME_CLI_LOCATION").trim();
            Hackatime.log.debug("Using $WAKATIME_CLI_LOCATION as CLI Executable: " + custom);
            return custom;
        }

        String ext = isWindows() ? ".exe" : "";
        return combinePaths(getResourcesLocation(), "hackatime-cli-" + osname() + "-" + architecture() + ext);
    }

    public static void installCLI() {
        File resourceDir = new File(getResourcesLocation());
        if (!resourceDir.exists()) resourceDir.mkdirs();

        checkMissingPlatformSupport();

        String url = getCLIDownloadUrl();
        String zipFile = combinePaths(getResourcesLocation(), "hackatime-cli.zip");

        if (downloadFile(url, zipFile)) {

            // Delete the old hackatime-cli if it exists (never wakatime-cli: other editors may use it)
            File file = new File(getCLILocation());
            recursiveDelete(file);

            File outputDir = new File(getResourcesLocation());
            try {
                unzip(zipFile, outputDir);
                if (!isWindows()) {
                    makeExecutable(getCLILocation());
                }
                File oldZipFile = new File(zipFile);
                oldZipFile.delete();
            } catch (IOException e) {
                Hackatime.log.warn(e);
            }
        }
        forgetCliFlagSupport();
    }

    /**
     * Whether the CLI's {@code --help} lists {@code flag} (ported from vscode-hackatime's {@code cliSupportsFlag}).
     * Cached per binary and flag. A probe that times out or prints nothing counts as "supported", like vscode.
     *
     * @param allowProbe false on the EDT: then an unprobed flag is reported as unsupported (left out) instead of
     *                   running the CLI.
     */
    public static boolean cliSupportsFlag(@NotNull String flag, boolean allowProbe) {
        String binary = getCLILocation();
        String key = binary + "\n" + flag;
        Boolean cached = FLAG_SUPPORT.get(key);
        if (cached != null) {
            return cached;
        }
        if (!allowProbe || !isCLIInstalled()) {
            return false;
        }
        Boolean supported = probeHelpForFlag(binary, flag);
        if (supported == null) {
            return true; // probe failed: assume yes, but probe again next time
        }
        FLAG_SUPPORT.put(key, supported);
        return supported;
    }

    /** Clears the {@link #cliSupportsFlag} cache (after the CLI was installed or upgraded). */
    public static void forgetCliFlagSupport() {
        FLAG_SUPPORT.clear();
    }

    /** True/false from {@code <cli> --help}; null when the probe timed out, failed or printed nothing. */
    @Nullable
    private static Boolean probeHelpForFlag(@NotNull String binary, @NotNull String flag) {
        File output = null;
        try {
            output = File.createTempFile("hackatime-cli-help.", ".txt");
            Process p = new ProcessBuilder(binary, "--help").redirectErrorStream(true)
                    .redirectOutput(output).start();
            if (!p.waitFor(CLI_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroy();
                return null;
            }
            String help = new String(Files.readAllBytes(output.toPath()), StandardCharsets.UTF_8);
            if (help.trim().isEmpty()) {
                return null;
            }
            return help.contains(flag);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException e) {
            Hackatime.log.debug("Couldn't run hackatime-cli --help: " + e.getMessage());
            return null;
        } finally {
            if (output != null) {
                output.delete();
            }
        }
    }

    private static void checkMissingPlatformSupport() {
        String osname = osname();
        String arch = architecture();

        // Assets of hackclub/hackatime-cli releases (v3.0.0).
        String[] validCombinations = {
            "android-arm",
            "android-arm64",
            "darwin-amd64",
            "darwin-arm64",
            "freebsd-386",
            "freebsd-amd64",
            "freebsd-arm",
            "linux-386",
            "linux-amd64",
            "linux-arm",
            "linux-arm64",
            "linux-riscv64",
            "netbsd-386",
            "netbsd-amd64",
            "netbsd-arm",
            "openbsd-386",
            "openbsd-amd64",
            "openbsd-arm",
            "openbsd-arm64",
            "windows-386",
            "windows-amd64",
            "windows-arm64",
         };
        if (!Arrays.asList(validCombinations).contains(osname + "-" + arch)) reportMissingPlatformSupport(osname, arch);
    }

    private static void reportMissingPlatformSupport(String osname, String architecture) {
        // Hackatime-only plugin: just log it, never call other servers.
        Hackatime.log.warn("hackatime-cli has no build for " + osname + "-" + architecture
                + "; Hackatime can't track time on this platform.");
    }

    private static String getCLIDownloadUrl() {
        return githubDownloadUrl + "/hackatime-cli-" + osname() + "-" + architecture() + ".zip";
    }

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 60_000;

    public static boolean downloadFile(String url, String saveAs) {
        File outFile = new File(saveAs);

        // create output directory if does not exist
        File outDir = outFile.getParentFile();
        if (!outDir.exists())
            outDir.mkdirs();

        Hackatime.log.debug("DownloadFile(" + url + ")");

        try {
            HttpURLConnection conn = openConnection(url);
            int statusCode = conn.getResponseCode();
            if (statusCode != HttpURLConnection.HTTP_OK) {
                Hackatime.log.warn("Downloading " + url + " failed with HTTP " + statusCode);
                conn.disconnect();
                return false;
            }
            try (InputStream inputStream = conn.getInputStream()) {
                Files.copy(inputStream, outFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            Hackatime.log.warn("Downloading " + url + " failed: " + e);
            return false;
        }
    }

    public static Response getUrlAsString(String url, @Nullable String lastModified, boolean updateLastModified) {
        Hackatime.log.debug("getUrlAsString(" + url + ")");

        int statusCode = -1;
        String body = "";
        String responseLastModified = null;
        try {
            HttpURLConnection conn = openConnection(url);
            if (lastModified != null && !lastModified.trim().isEmpty()) {
                conn.setRequestProperty("If-Modified-Since", lastModified.trim());
            }
            statusCode = conn.getResponseCode();
            if (statusCode == HttpURLConnection.HTTP_NOT_MODIFIED) {
                conn.disconnect();
                return null;
            }
            InputStream stream = statusCode < 400 ? conn.getInputStream() : conn.getErrorStream();
            if (stream != null) {
                try (InputStream inputStream = stream) {
                    body = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            if (updateLastModified && statusCode == HttpURLConnection.HTTP_OK)
                responseLastModified = conn.getHeaderField("Last-Modified");
        } catch (IOException | RuntimeException e) {
            Hackatime.log.warn("Request to " + url + " failed: " + e);
        }
        return new Response(statusCode, body, responseLastModified);
    }

    /**
     * Opens a connection that uses the {@code proxy} from ~/.wakatime.cfg, if one is set, for this connection only.
     * Certificates are always verified, and no JVM-wide state (default SSL factory, proxy system properties, default
     * Authenticator) is touched, because that would affect the whole IDE (KI-55).
     */
    private static HttpURLConnection openConnection(String url) throws IOException {
        URL target = URI.create(url).toURL();
        ConfiguredProxy configured = configuredProxy();
        HttpURLConnection conn = (HttpURLConnection) (configured == null
                ? target.openConnection()
                : target.openConnection(configured.proxy));
        if (configured != null && configured.authenticator != null) {
            conn.setAuthenticator(configured.authenticator);
        }
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "hackatime-jetbrains (" + Hackatime.WEBSITE_URL + ")");
        return conn;
    }

    private static final class ConfiguredProxy {
        final Proxy proxy;
        @Nullable final Authenticator authenticator;

        ConfiguredProxy(Proxy proxy, @Nullable Authenticator authenticator) {
            this.proxy = proxy;
            this.authenticator = authenticator;
        }
    }

    /** The {@code proxy} setting from ~/.wakatime.cfg as a {@link Proxy}, or null if there is none or it's invalid. */
    @Nullable
    private static ConfiguredProxy configuredProxy() {
        String proxyConfig = ConfigFile.get("settings", "proxy", false);
        if (proxyConfig == null || proxyConfig.trim().isEmpty())
            return null;
        proxyConfig = proxyConfig.trim();
        try {
            URI proxyUrl = new URI(proxyConfig.contains("://") ? proxyConfig : "http://" + proxyConfig);
            String host = proxyUrl.getHost();
            if (host == null || host.trim().isEmpty()) {
                Hackatime.log.warn("Ignoring the proxy setting, it has no host: " + Hackatime.maskProxy(proxyConfig));
                return null;
            }
            String scheme = proxyUrl.getScheme() == null ? "http" : proxyUrl.getScheme().toLowerCase();
            boolean socks = scheme.startsWith("socks");
            int port = proxyUrl.getPort() > 0 ? proxyUrl.getPort() : (socks ? 1080 : ("https".equals(scheme) ? 443 : 80));
            Proxy proxy = new Proxy(socks ? Proxy.Type.SOCKS : Proxy.Type.HTTP, new InetSocketAddress(host, port));

            Authenticator authenticator = null;
            String userInfo = proxyUrl.getUserInfo();
            if (userInfo != null && !userInfo.isEmpty()) {
                int colon = userInfo.indexOf(':');
                final String user = colon < 0 ? userInfo : userInfo.substring(0, colon);
                final char[] pass = colon < 0 ? new char[0] : userInfo.substring(colon + 1).toCharArray();
                authenticator = new Authenticator() {
                    @Override
                    protected PasswordAuthentication getPasswordAuthentication() {
                        return getRequestorType() == RequestorType.PROXY ? new PasswordAuthentication(user, pass) : null;
                    }
                };
            }
            return new ConfiguredProxy(proxy, authenticator);
        } catch (URISyntaxException | IllegalArgumentException e) {
            Hackatime.log.warn("Ignoring the proxy setting, it must look like https://user:pass@host:port: "
                    + Hackatime.maskProxy(proxyConfig));
            return null;
        }
    }

    private static void unzip(String zipFile, File outputDir) throws IOException {
        if(!outputDir.exists())
            outputDir.mkdirs();

        byte[] buffer = new byte[1024];
        ZipInputStream zis = new ZipInputStream(new FileInputStream(zipFile));
        ZipEntry ze = zis.getNextEntry();

        while (ze != null) {
            String fileName = ze.getName();
            File newFile = new File(outputDir, fileName);

            if (ze.isDirectory()) {
                newFile.mkdirs();
            } else {
                FileOutputStream fos = new FileOutputStream(newFile.getAbsolutePath());
                int len;
                while ((len = zis.read(buffer)) > 0) {
                    fos.write(buffer, 0, len);
                }
                fos.close();
            }

            ze = zis.getNextEntry();
        }

        zis.closeEntry();
        zis.close();
    }

    private static void recursiveDelete(File path) {
        if(path.exists()) {
            if (isDirectory(path)) {
                File[] files = path.listFiles();
                for (int i = 0; i < files.length; i++) {
                    if (isDirectory(files[i])) {
                        recursiveDelete(files[i]);
                    } else {
                        files[i].delete();
                    }
                }
            }
            path.delete();
        }
    }

    public static boolean is64bit() {
        return System.getProperty("os.arch").indexOf("64") != -1;
    }

    public static boolean isWindows() {
        return System.getProperty("os.name").contains("Windows");
    }

    public static String osname() {
        if (isWindows()) return "windows";
        String os = System.getProperty("os.name").toLowerCase();
        if (os.contains("mac") || os.contains("darwin")) return "darwin";
        if (os.contains("linux")) return "linux";
        return os;
    }

    public static String architecture() {
        String arch = System.getProperty("os.arch");
        if (arch.contains("386") || arch.contains("32")) return "386";
        if (arch.equals("aarch64")) return "arm64";
        if (osname().equals("darwin") && arch.contains("arm")) return "arm64";
        if (arch.contains("64")) return "amd64";
        return arch;
    }

    public static String combinePaths(String... args) {
        File path = null;
        for (String arg : args) {
            if (arg != null) {
                if (path == null)
                    path = new File(arg);
                else
                    path = new File(path, arg);
            }
        }
        if (path == null)
            return null;
        return path.toString();
    }

    private static void makeExecutable(String filePath) throws IOException {
        File file = new File(filePath);
        try {
            file.setExecutable(true);
        } catch(SecurityException e) {
            Hackatime.warnException(e);
        }
    }

    private static boolean isSymLink(File filepath) {
        try {
            return Files.isSymbolicLink(filepath.toPath());
        } catch(SecurityException e) {
            Hackatime.warnException(e);
            return false;
        }
    }

    private static boolean isDirectory(File filepath) {
        try {
            return filepath.isDirectory();
        } catch(SecurityException e) {
            Hackatime.warnException(e);
            return false;
        }
    }

    public static void createSymlink(String source, String destination) {
        File sourceLink = new File(source);
        if (isDirectory(sourceLink)) recursiveDelete(sourceLink);
        if (!isWindows()) {
            if (!isSymLink(sourceLink)) {
                recursiveDelete(sourceLink);
                try {
                    Files.createSymbolicLink(sourceLink.toPath(), new File(destination).toPath());
                } catch (Exception e) {
                    Hackatime.warnException(e);
                    try {
                        Files.copy(new File(destination).toPath(), sourceLink.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } catch (Exception ex) {
                        Hackatime.warnException(ex);
                    }
                }
            }
        } else {
            try {
                Files.copy(new File(destination).toPath(), sourceLink.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception e) {
                Hackatime.warnException(e);
            }
        }
    }
}
