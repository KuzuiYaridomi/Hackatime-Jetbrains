package com.hackatime.intellij.plugin;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.wm.StatusBar;
import com.intellij.openapi.wm.WindowManager;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Today's coding time from Hackatime, for the status bar and toolbar.
 *
 * Uses GET /api/hackatime/v1/users/current/summaries?start=today&end=today (API-key auth, the user's local
 * timezone), which returns today's grand total AND a per-project breakdown in one request. That lets each IDE
 * window show the time for its own project. Fetched at most once a minute, always off the EDT.
 */
public final class HackatimeTodayStats {

    private static final String SUMMARIES_URL =
            "https://hackatime.hackclub.com/api/hackatime/v1/users/current/summaries";
    private static final long MIN_REFRESH_INTERVAL_MS = 60_000;

    /** Immutable result of one fetch. */
    static final class Snapshot {
        final long totalSeconds;
        final Map<String, Long> projectSeconds; // keys lower-cased
        final LocalDate day;

        Snapshot(long totalSeconds, Map<String, Long> projectSeconds, LocalDate day) {
            this.totalSeconds = totalSeconds;
            this.projectSeconds = projectSeconds;
            this.day = day;
        }
    }

    private static volatile Snapshot latest = null;
    private static volatile boolean lastFetchFailed = false;
    private static volatile long lastFetchStartedMs = 0;
    /** Send our local timezone id; switched off if Hackatime rejects it (it then uses the account's timezone). */
    private static volatile boolean sendTimezone = true;
    private static final AtomicBoolean FETCH_IN_PROGRESS = new AtomicBoolean(false);

    /** What wakatime-cli said the last time it sent heartbeats (from its exit code). */
    public enum CliState { OK, OFFLINE, CONFIG_ERROR, INVALID_KEY }

    private static volatile CliState cliState = CliState.OK;

    /** How long "Hackatime connected!" stays in the status bar after the key was verified. */
    private static final long CONNECTED_BANNER_MS = 4_000;
    private static volatile long connectedBannerUntilMs = 0;

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private HackatimeTodayStats() {
    }

    /**
     * Fetch fresh numbers in the background (rate-limited unless {@code force}), then repaint every open
     * project's Hackatime status bar widget.
     */
    public static void refreshAsync(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastFetchStartedMs < MIN_REFRESH_INTERVAL_MS) {
            return;
        }
        if (!FETCH_IN_PROGRESS.compareAndSet(false, true)) {
            return;
        }
        lastFetchStartedMs = now;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                fetch();
            } finally {
                FETCH_IN_PROGRESS.set(false);
                repaintWidgets();
            }
        });
    }

    private static void fetch() {
        String apiKey = ConfigFile.getApiKey();
        if (apiKey == null || apiKey.isEmpty()) {
            return; // not logged in; statusBarText() shows the login hint
        }
        LocalDate today = LocalDate.now();
        try {
            HttpResponse<String> response = requestSummaries(apiKey, today, sendTimezone);
            if (response.statusCode() == 400 && sendTimezone) {
                // Hackatime rejects some legacy zone ids Java reports on Windows (e.g. "Asia/Calcutta").
                // Fall back to the timezone saved in the user's Hackatime account from now on.
                sendTimezone = false;
                response = requestSummaries(apiKey, today, false);
            }
            if (response.statusCode() != 200) {
                Hackatime.log.debug("Hackatime summaries request returned HTTP " + response.statusCode());
                lastFetchFailed = true;
                return;
            }
            latest = parse(response.body(), today);
            lastFetchFailed = false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            lastFetchFailed = true;
        } catch (Exception e) {
            Hackatime.log.debug("Couldn't fetch today's Hackatime stats: " + e.getMessage());
            lastFetchFailed = true;
        }
    }

    private static HttpResponse<String> requestSummaries(String apiKey, LocalDate day, boolean withTimezone)
            throws java.io.IOException, InterruptedException {
        String url = SUMMARIES_URL + "?start=" + day + "&end=" + day;
        if (withTimezone) {
            url += "&timezone=" + URLEncoder.encode(ZoneId.systemDefault().getId(), StandardCharsets.UTF_8);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Basic "
                        + Base64.getEncoder().encodeToString(apiKey.getBytes(StandardCharsets.UTF_8)))
                .header("Accept", "application/json")
                .header("User-Agent", "hackatime-jetbrains/" + Hackatime.VERSION)
                .GET()
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /** Parses {"data":[{"grand_total":{"total_seconds":N}, "projects":[{"name":..,"total_seconds":..}]}]}. */
    static Snapshot parse(String body, LocalDate day) {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        long total = 0;
        Map<String, Long> projects = new HashMap<>();
        if (root.has("data") && root.get("data").isJsonArray()) {
            for (JsonElement dayElement : root.getAsJsonArray("data")) {
                if (!dayElement.isJsonObject()) continue;
                JsonObject dayObject = dayElement.getAsJsonObject();
                if (dayObject.has("grand_total") && dayObject.get("grand_total").isJsonObject()) {
                    total += seconds(dayObject.getAsJsonObject("grand_total"));
                }
                if (dayObject.has("projects") && dayObject.get("projects").isJsonArray()) {
                    JsonArray list = dayObject.getAsJsonArray("projects");
                    for (JsonElement p : list) {
                        if (!p.isJsonObject()) continue;
                        JsonObject project = p.getAsJsonObject();
                        if (!project.has("name") || !project.get("name").isJsonPrimitive()) continue;
                        String name = project.get("name").getAsString().toLowerCase(Locale.ROOT);
                        projects.merge(name, seconds(project), Long::sum);
                    }
                }
            }
        }
        return new Snapshot(total, Collections.unmodifiableMap(projects), day);
    }

    private static long seconds(JsonObject o) {
        if (o.has("total_seconds") && o.get("total_seconds").isJsonPrimitive()) {
            return (long) o.get("total_seconds").getAsDouble();
        }
        return 0;
    }

    /**
     * Called when the API key was verified (IDE start or a fresh login). Replaces the old "connected" dialogs (D38):
     * the status bar shows "Hackatime connected!" for a few seconds, then "Start coding!" until today has time.
     */
    public static void announceConnected() {
        connectedBannerUntilMs = System.currentTimeMillis() + CONNECTED_BANNER_MS;
        repaintWidgets();
        // Repaint again when the banner expires, so it is replaced even if nothing else triggers a repaint.
        AppExecutorUtil.getAppScheduledExecutorService().schedule(
                HackatimeTodayStats::repaintWidgets, CONNECTED_BANNER_MS + 100, TimeUnit.MILLISECONDS);
    }

    /** Text for the status bar widget of {@code project}. */
    public static @NotNull String statusBarText(@Nullable Project project) {
        if (ConfigFile.getApiKey().isEmpty() && !ConfigFile.usingVaultCmd()) {
            return "Hackatime: log in";
        }
        if (System.currentTimeMillis() < connectedBannerUntilMs) {
            return "Hackatime connected!";
        }
        if (cliState == CliState.INVALID_KEY) {
            return "Hackatime: log in again";
        }
        if (cliState == CliState.CONFIG_ERROR) {
            return "Hackatime: check config";
        }
        Snapshot snapshot = latest;
        if (snapshot == null || !snapshot.day.equals(LocalDate.now())) {
            if (snapshot == null && lastFetchFailed) {
                return "Hackatime: offline";
            }
            refreshAsync(false);
            return "Hackatime: initializing…";
        }
        if (snapshot.totalSeconds == 0) {
            return "Start coding!"; // nothing tracked today yet; turns into the times once heartbeats arrive
        }
        String total = formatDuration(snapshot.totalSeconds);
        Long projectSeconds = projectSeconds(snapshot, project);
        if (project == null || projectSeconds == null) {
            return "Today: " + total;
        }
        return project.getName() + ": " + formatDuration(projectSeconds) + " · Today: " + total;
    }

    /** Longer description for tooltips. */
    public static @NotNull String tooltip(@Nullable Project project) {
        if (ConfigFile.getApiKey().isEmpty() && !ConfigFile.usingVaultCmd()) {
            return "Hackatime: not connected. Click to log in.";
        }
        if (cliState == CliState.INVALID_KEY) {
            return "Hackatime didn't accept your API key, so new activity isn't saved. Click → Log In / Switch Account…";
        }
        if (cliState == CliState.CONFIG_ERROR) {
            return "hackatime-cli couldn't read " + ConfigFile.getConfigFilePath()
                    + ". Click → Open Config File to fix it.";
        }
        String offlineNote = cliState == CliState.OFFLINE
                ? " - offline: your activity is kept and synced once Hackatime is reachable" : "";
        Snapshot snapshot = latest;
        if (snapshot == null) {
            return "Hackatime: loading today's coding time…" + offlineNote;
        }
        StringBuilder sb = new StringBuilder("Hackatime today: ").append(formatDuration(snapshot.totalSeconds));
        Long projectSeconds = projectSeconds(snapshot, project);
        if (project != null) {
            sb.append(" (").append(project.getName()).append(": ")
                    .append(formatDuration(projectSeconds == null ? 0 : projectSeconds)).append(")");
        }
        if (lastFetchFailed) {
            sb.append(" - couldn't refresh, showing last known value");
        }
        sb.append(offlineNote);
        return sb.toString();
    }

    /** Called after every wakatime-cli run. Repaints the widgets only when the state actually changed. */
    public static void setCliState(@NotNull CliState state) {
        if (cliState == state) {
            return;
        }
        cliState = state;
        repaintWidgets();
        if (state == CliState.OK) {
            refreshAsync(false);
        }
    }

    private static @Nullable Long projectSeconds(Snapshot snapshot, @Nullable Project project) {
        if (project == null || project.isDisposed()) {
            return null;
        }
        // Hackatime stores the project name wakatime-cli detected (usually the git repo / folder name),
        // which normally equals the IDE project name. 0 when nothing was tracked for it yet today.
        String key = project.getName().toLowerCase(Locale.ROOT);
        Long seconds = snapshot.projectSeconds.get(key);
        if (seconds == null && project.getBasePath() != null) {
            String folder = new java.io.File(project.getBasePath()).getName().toLowerCase(Locale.ROOT);
            seconds = snapshot.projectSeconds.get(folder);
        }
        return seconds == null ? 0L : seconds;
    }

    /** 0m, 45m, 2h 5m */
    static @NotNull String formatDuration(long totalSeconds) {
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        if (hours == 0) {
            return minutes + "m";
        }
        return hours + "h " + minutes + "m";
    }

    /** Clears cached numbers (e.g. after switching accounts) and fetches again. */
    public static void reset() {
        latest = null;
        lastFetchFailed = false;
        cliState = CliState.OK; // a new key: forget the old key's "invalid" state
        refreshAsync(true);
    }

    static void repaintWidgets() {
        ApplicationManager.getApplication().invokeLater(() -> {
            for (Project project : ProjectManager.getInstance().getOpenProjects()) {
                if (project.isDisposed()) continue;
                StatusBar statusBar = WindowManager.getInstance().getStatusBar(project);
                if (statusBar != null) {
                    statusBar.updateWidget(Hackatime.STATUS_BAR_WIDGET_ID);
                }
            }
        }, ModalityState.any());
    }
}
