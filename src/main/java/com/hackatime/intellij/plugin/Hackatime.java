/* ==========================================================
File:        Hackatime.java
Description: Automatic time tracking for JetBrains IDEs.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import com.hackatime.intellij.plugin.actions.HackatimeLoginAction;
import com.hackatime.intellij.plugin.ai.AiActivityDetector;
import com.hackatime.intellij.plugin.ai.AiActivitySync;
import com.hackatime.intellij.plugin.onboarding.HackClubChecks;
import com.hackatime.intellij.plugin.onboarding.HackatimeUiStateService;
import com.intellij.ide.BrowserUtil;
import com.intellij.ide.DataManager;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationInfo;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ApplicationNamesInfo;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.LogLevel;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.*;
import com.intellij.openapi.editor.event.EditorEventMulticaster;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectLocator;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.net.HttpConfigurable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.awt.KeyboardFocusManager;
import java.io.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Application-level service that owns heartbeat collection and sending.
 * Replaces the old (deprecated) ApplicationComponent; started lazily from
 * {@link HackatimeStartupActivity} when the first project opens, and disposed by the platform on IDE shutdown.
 */
@Service(Service.Level.APP)
public final class Hackatime implements Disposable {

    public static final String PLUGIN_ID = "com.hackclub.hackatime";
    public static final String STATUS_BAR_WIDGET_ID = "Hackatime";
    public static final String WEBSITE_URL = "https://hackatime.hackclub.com";

    /**
     * While you keep working in the same file, a new heartbeat is recorded at most this often (seconds). Switching
     * files or saving always records one. 30 s (upstream: 120 s) keeps Hackatime and the status bar close to live (D37).
     */
    public static final BigDecimal FREQUENCY = new BigDecimal(30);
    public static final Logger log = Logger.getInstance("Hackatime");

    public static String VERSION;
    public static String IDE_NAME;
    public static String IDE_VERSION;
    public static Boolean DEBUG = false;
    public static Boolean METRICS = false;
    public static Boolean DEBUG_CHECKED = false;
    public static Boolean STATUS_BAR = false;
    public static Boolean READY = false;
    public static String lastFile = null;
    public static BigDecimal lastTime = new BigDecimal(0);
    public static Map<String, LineStats> lineStatsCache = new HashMap<String, LineStats>();
    /** Lines added (+) / removed (-) per file since its last heartbeat, split by who made them (D40). */
    public static Map<String, Integer> humanLineChanges = new HashMap<String, Integer>();
    public static Map<String, Integer> aiLineChanges = new HashMap<String, Integer>();
    public static Map<String, Boolean> filesWithHumanTyping = new HashMap<String, Boolean>();
    private static final java.util.concurrent.ConcurrentHashMap<String, String> projectNameCache = new java.util.concurrent.ConcurrentHashMap<>();
    private static final AtomicBoolean UNKNOWN_PROJECT_WARNED = new AtomicBoolean(false);

    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .create();

    /** Category of the last heartbeat: a change (e.g. coding → ai coding) always records a new heartbeat. */
    private static volatile String lastCategory = HeartbeatCategory.CODING;
    /** Last saved cursor per file: {line, column, time ms}. A save at the same spot within 10 min is a duplicate. */
    private static final Map<String, long[]> lastWritePosition = new HashMap<>();
    private static final long DUPLICATE_WRITE_MS = 10 * 60_000;
    /** Files being reloaded from disk right now (git pull, an agent CLI…): their changes aren't the user's typing (D41). */
    private static final java.util.Set<String> RELOADING_FILES = ConcurrentHashMap.newKeySet();
    /**
     * Sent with every heartbeat batch that has no "ai coding" heartbeat: stops hackatime-cli from parsing AI agent
     * transcripts there. Otherwise it relabels the user's own typing as "ai coding" whenever any AI session (in any
     * project) was active within 2-30 min, and stamps this IDE's project onto those transcripts (D42, KI-62).
     */
    static final String SYNC_AI_DISABLED_FLAG = "--sync-ai-disabled";

    /** hackatime-cli exit codes (same as wakatime-cli's exitcode package). */
    private static final int EXIT_API_ERROR = 102;
    private static final int EXIT_CONFIG_PARSE = 103;
    private static final int EXIT_INVALID_KEY = 104;
    private static final int EXIT_BACKOFF = 112;
    private static final long CLI_TIMEOUT_SECONDS = 120;
    private static final long INVALID_KEY_NOTICE_INTERVAL_MS = 24 * 60 * 60_000L;
    private static volatile long lastInvalidKeyNoticeMs = 0;

    private static final int QUEUE_TIMEOUT_SECONDS = 30;
    private static ConcurrentLinkedQueue<Heartbeat> heartbeatsQueue = new ConcurrentLinkedQueue<Heartbeat>();
    private static ScheduledFuture<?> scheduledFixture;
    private static ScheduledFuture<?> statsRefreshFuture;

    private final AtomicBoolean started = new AtomicBoolean(false);

    public Hackatime() {
    }

    public static Hackatime getInstance() {
        return ApplicationManager.getApplication().getService(Hackatime.class);
    }

    /**
     * Starts heartbeat tracking. Safe to call many times (e.g. once per opened project); only the first call does
     * anything.
     */
    public void ensureStarted() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        VERSION = readPluginVersion();
        log.info("Initializing Hackatime plugin v" + VERSION + " (" + WEBSITE_URL + ")");

        // Set runtime constants
        IDE_NAME = ApplicationNamesInfo.getInstance().getFullProductName().replaceAll(" ", "").toLowerCase();
        IDE_VERSION = ApplicationInfo.getInstance().getFullVersion();

        setupConfigs();
        setLoggingLevel();
        setupStatusBar();
        checkCli();
        setupEventListeners();
        setupQueueProcessor();
    }

    /**
     * Our own version, baked into a resource by Gradle (processResources, see build.gradle.kts). Deliberately not
     * looked up through PluginManager / PluginManagerCore: those lookups are internal API in newer IDEs (D36).
     */
    static String readPluginVersion() {
        try (InputStream in = Hackatime.class.getResourceAsStream("hackatime-plugin.properties")) {
            if (in == null) {
                log.warn("hackatime-plugin.properties is missing from the plugin jar; version unknown.");
                return "unknown";
            }
            Properties props = new Properties();
            props.load(in);
            String version = props.getProperty("version", "").trim();
            // An unexpanded "${version}" means the resource wasn't processed by Gradle (e.g. an IDE-only build).
            return version.isEmpty() || version.contains("${") ? "unknown" : version;
        } catch (IOException e) {
            log.warn("Couldn't read the Hackatime plugin version: " + e.getMessage());
            return "unknown";
        }
    }

    private void checkCli() {
        ApplicationManager.getApplication().executeOnPooledThread(new Runnable() {
            public void run() {
                if (Dependencies.usingCustomCli()) {
                    if (Dependencies.isCLIOld()) {
                        log.warn("$WAKATIME_CLI_LOCATION is out of date, please update it.");
                    }
                } else if (!Dependencies.isCLIInstalled()) {
                    log.info("Downloading and installing hackatime-cli...");
                    Dependencies.installCLI();
                    log.info("Finished downloading and installing hackatime-cli.");
                } else if (Dependencies.isCLIOld()) {
                    log.info("Upgrading hackatime-cli ...");
                    Dependencies.installCLI();
                    log.info("Finished upgrading hackatime-cli.");
                } else {
                    log.info("hackatime-cli is up to date.");
                }
                if (!Dependencies.isCLIInstalled()) {
                    log.warn("hackatime-cli isn't installed (download failed?); heartbeats stay queued until it is.");
                    return;
                }
                // Same convenience link as vscode-hackatime (~/.wakatime/hackatime-cli). Never touches wakatime-cli,
                // which other editors' plugins may use.
                if (!Dependencies.usingCustomCli()) {
                    Dependencies.createSymlink(
                            Dependencies.combinePaths(Dependencies.getResourcesLocation(), "hackatime-cli"),
                            Dependencies.getCLILocation());
                }
                // Probe --help now (off the EDT), so sending heartbeats never has to wait for it.
                boolean optOut = Dependencies.cliSupportsFlag(SYNC_AI_DISABLED_FLAG, true);
                log.debug("hackatime-cli location: " + Dependencies.getCLILocation() + " (supports "
                        + SYNC_AI_DISABLED_FLAG + ": " + optOut + ")");
                Hackatime.READY = true;
            }
        });
    }

    /**
     * Returns the IDE project name to send as --alternate-project, or null when there is no usable name.
     * Returning null (instead of a made-up name like "Unknown Project") lets wakatime-cli detect the project from
     * git/folders itself, and lets exclude_unknown_project = true actually exclude it.
     */
    @Nullable
    public static String detectProjectName(@Nullable Project project) {
        if (project == null || project.isDefault()) {
            logUnknownProject();
            return null;
        }

        String id = project.getLocationHash();
        String name = project.getName();
        if (name == null || name.trim().isEmpty()) {
            String cached = projectNameCache.get(id);
            if (cached == null) {
                logUnknownProject();
            }
            return cached;
        }

        String sanitizedName = name.trim();
        projectNameCache.put(id, sanitizedName);
        return sanitizedName;
    }

    /**
     * Log only, no balloon. This happens routinely (e.g. a document changed by the IDE with no editor open, right
     * after startup), and wakatime-cli still detects the project from git or the folder, so a warning only confused.
     */
    private static void logUnknownProject() {
        if (UNKNOWN_PROJECT_WARNED.compareAndSet(false, true)) {
            log.info("No IDE project for some activity; hackatime-cli will detect the project from git/folder.");
        }
    }

    /**
     * Project of an edited document: the project of an editor showing it, else the project that contains the file
     * (e.g. an agent editing a file that isn't open).
     */
    @Nullable
    public static Project projectFor(@NotNull VirtualFile file, @Nullable Document document) {
        Project project = document != null ? getProject(document) : null;
        return project != null ? project : guessProject(file);
    }

    /**
     * Project that contains {@code file}, for events that don't come with one (e.g. no editor shows the file).
     * <p>
     * Never takes the read lock where the platform forbids it (KI-71). Since 2025.3 some code changes documents from
     * {@code Dispatchers.UI} (the new terminal writes its output that way), and a read action there is reported as
     * "Error in plugin Hackatime" ({@code LockAccessDisallowed}). So: an editor showing the file answers first (no
     * lock needed); then the project index directly if we already have read access, or through a read action off the
     * EDT; on a lock-free EDT we give up and return null (the heartbeat then has no IDE project, like before login).
     */
    @Nullable
    private static Project guessProject(@NotNull VirtualFile file) {
        try {
            Document document = FileDocumentManager.getInstance().getCachedDocument(file);
            Project shown = document != null ? getProject(document) : null;
            if (shown != null) {
                return shown;
            }
            Application app = ApplicationManager.getApplication();
            if (app.isReadAccessAllowed()) {
                return ProjectLocator.getInstance().guessProjectForFile(file);
            }
            if (app.isDispatchThread()) {
                return null;
            }
            return ReadAction.compute(() -> ProjectLocator.getInstance().guessProjectForFile(file));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Documents that aren't source files: the terminal's output, consoles, in-memory files (LightVirtualFile). Their
     * changes aren't the user's coding, and the new terminal changes its document from {@code Dispatchers.UI}, where
     * we must not take the read lock at all (KI-71).
     */
    public static boolean isNonSourceDocument(@NotNull Document document, @NotNull VirtualFile file) {
        // Code With Me guest files ("cwm") are tracked on purpose (see appendHeartbeat), whatever their class.
        if (file instanceof LightVirtualFile && !"cwm".equals(file.getFileSystem().getProtocol())) {
            return true;
        }
        for (Editor editor : EditorFactory.getInstance().getEditors(document)) {
            if (isConsoleEditor(editor)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Terminal / Run / Debug console editors. Not coding, and the new terminal scrolls and moves its caret from
     * {@code Dispatchers.UI} (KI-71), so the caret, mouse and scroll listeners ignore them.
     */
    public static boolean isConsoleEditor(@NotNull Editor editor) {
        return editor.getEditorKind() == EditorKind.CONSOLE;
    }

    private void setupEventListeners() {
        ApplicationManager.getApplication().invokeLater(() -> {
            // Every listener is tied to this service (the parent Disposable), so the platform removes them all
            // when the IDE shuts down or the plugin is unloaded - no leaked listeners.
            Disposable parent = Hackatime.this;

            // save file: CustomSaveListener is registered declaratively in plugin.xml (<applicationListeners>),
            // which works on every IDE version. (FileDocumentManagerListener.TOPIC doesn't exist in 2023.1, and
            // AppTopics.FILE_DOCUMENT_SYNC is deprecated.)

            EditorEventMulticaster multicaster = EditorFactory.getInstance().getEventMulticaster();
            // edit document
            multicaster.addDocumentListener(new CustomDocumentListener(), parent);
            // mouse press
            multicaster.addEditorMouseListener(new CustomEditorMouseListener(), parent);
            // scroll document
            multicaster.addVisibleAreaListener(new CustomVisibleAreaListener(), parent);
            // caret moved
            multicaster.addCaretListener(new CustomCaretListener(), parent);
        });
    }

    private void setupQueueProcessor() {
        scheduledFixture = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(
                Hackatime::processHeartbeatQueue, QUEUE_TIMEOUT_SECONDS, QUEUE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        // Keep the status bar time fresh even while idle (time can also come from other editors).
        statsRefreshFuture = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(
                () -> HackatimeTodayStats.refreshAsync(false), 60, 60, TimeUnit.SECONDS);
    }

    private static void checkDebug() {
        if (DEBUG_CHECKED)
            return;
        DEBUG_CHECKED = true;
        if (!DEBUG)
            return;
        ApplicationManager.getApplication().invokeLater(new Runnable() {
            public void run() {
                Messages.showWarningDialog(
                        "Your IDE may respond slower. Disable debug mode from Tools -> Hackatime Settings.",
                        "Hackatime Debug Mode Enabled");
            }
        });
    }

    @Override
    public void dispose() {
        // Editor listeners are disposed automatically (this service is their parent).
        if (scheduledFixture != null) {
            scheduledFixture.cancel(false);
        }
        if (statsRefreshFuture != null) {
            statsRefreshFuture.cancel(false);
        }
        AiActivitySync.dispose();
        // Send what's left before exiting. Don't wait for wakatime-cli: this can run on the EDT during shutdown.
        flushHeartbeatQueue(false);
    }

    public static BigDecimal getCurrentTimestamp() {
        return new BigDecimal(String.valueOf(System.currentTimeMillis() / 1000.0)).setScale(4,
                java.math.RoundingMode.HALF_UP);
    }

    public static void appendHeartbeat(final VirtualFile file, final Project project, final boolean isWrite,
            @Nullable final LineStats lineStats) {
        appendHeartbeat(file, project, isWrite, lineStats, null);
    }

    /**
     * Records a heartbeat for {@code file}. {@code editor} is the editor the activity happened in (null when unknown);
     * it tells a diff viewer ("code reviewing") apart from a normal editor.
     */
    public static void appendHeartbeat(final VirtualFile file, final Project project, final boolean isWrite,
            @Nullable final LineStats lineStats, @Nullable final Editor editor) {
        checkDebug();

        if (!shouldLogFile(file))
            return;

        final Project resolvedProject = project != null ? project : guessProject(file);

        // A pull-request diff shows file contents that aren't on disk (D47). Use the checked-out file at the same
        // path when there is one; otherwise send it as an unsaved entity so hackatime-cli doesn't drop it.
        String filePath = file.getPath();
        boolean diffContentNotOnDisk = false;
        if (editor != null && editor.getEditorKind() == EditorKind.DIFF && !file.isInLocalFileSystem()
                && !"cwm".equals(file.getFileSystem().getProtocol())) {
            String localPath = localPathForDiffContent(filePath, resolvedProject);
            if (localPath != null) {
                filePath = localPath;
            } else {
                filePath = absoluteDiffPath(filePath, resolvedProject);
                diffContentNotOnDisk = true;
            }
        }

        if (filePath.contains("/var/cache/")) {
            return;
        }

        AiActivitySync.onActivity();
        // Refresh today's time (rate-limited); the widget repaints itself when new numbers arrive.
        updateStatusBarText();

        final BigDecimal time = Hackatime.getCurrentTimestamp();
        final String category = HeartbeatCategory.resolve(resolvedProject, editor);
        final boolean categoryChanged = !category.equals(Hackatime.lastCategory);
        if (!isWrite && filePath.equals(Hackatime.lastFile) && !enoughTimePassed(time) && !categoryChanged) {
            return;
        }
        if (isWrite && isDuplicateWrite(filePath, lineStats)) {
            return;
        }

        Hackatime.lastFile = filePath;
        Hackatime.lastTime = time;
        Hackatime.lastCategory = category;

        final String projectName = detectProjectName(resolvedProject);
        final String language = Hackatime.getLanguage(file);
        final String machineName = getMachineName();
        final String userAgent = pluginString();

        String localFile = null;
        if (file.getFileSystem().getProtocol().equals("cwm")) {
            try {
                byte[] content = file.contentsToByteArray(true);
                File tempFile = FileUtil.createTempFile("hackatime.", file.getName());
                FileUtil.writeToFile(tempFile, content);
                localFile = tempFile.getAbsolutePath();
            } catch (IOException e) {
                warnException(e);
                return;
            }
        }
        final String localFilePath = localFile;
        final String entityPath = filePath;
        final boolean unsavedEntity = diffContentNotOnDisk || !file.exists();
        final int[] lineChanges = popLineChanges(filePath);

        ApplicationManager.getApplication().executeOnPooledThread(new Runnable() {
            public void run() {
                String projectFolder = detectProjectFolder(resolvedProject, file);

                Heartbeat h = new Heartbeat();
                h.entity = entityPath;
                h.timestamp = time;
                h.isWrite = isWrite;
                h.isUnsavedFile = unsavedEntity;
                h.project = projectName;
                h.projectFolder = projectFolder;
                h.language = language;
                h.category = category;
                h.machineName = machineName;
                h.userAgent = userAgent;
                if (lineStats != null) {
                    h.lineCount = lineStats.lineCount;
                    h.lineNumber = lineStats.lineNumber;
                    h.cursorPosition = lineStats.cursorPosition;
                }
                h.humanLineChanges = lineChanges[0];
                h.aiLineChanges = lineChanges[1];

                if (localFilePath != null) {
                    h.localFile = localFilePath;
                }

                heartbeatsQueue.add(h);

                HackClubChecks.checkGitRepository(resolvedProject, projectName, projectFolder);
            }
        });
    }

    /** The checked-out file at the path a diff shows (absolute, or relative to the project), or null. */
    @Nullable
    private static String localPathForDiffContent(@NotNull String path, @Nullable Project project) {
        VirtualFile local = LocalFileSystem.getInstance().findFileByPath(path);
        if (local == null && project != null && project.getBasePath() != null && !new File(path).isAbsolute()) {
            local = LocalFileSystem.getInstance().findFileByPath(project.getBasePath() + "/" + trimLeadingSlashes(path));
        }
        return local != null && !local.isDirectory() ? local.getPath() : null;
    }

    /** Makes a diff's relative path absolute under the project folder, so hackatime-cli can find the project. */
    @NotNull
    private static String absoluteDiffPath(@NotNull String path, @Nullable Project project) {
        if (new File(path).isAbsolute() || project == null || project.getBasePath() == null) {
            return path;
        }
        return project.getBasePath() + "/" + trimLeadingSlashes(path);
    }

    private static String trimLeadingSlashes(String path) {
        int i = 0;
        while (i < path.length() && (path.charAt(i) == '/' || path.charAt(i) == '\\')) i++;
        return path.substring(i);
    }

    /** Folder of the project the file belongs to (its content root), for wakatime-cli's --project-folder. */
    @Nullable
    static String detectProjectFolder(@Nullable Project project, @NotNull VirtualFile file) {
        if (project == null || project.isDefault() || project.isDisposed()) {
            return null;
        }
        try {
            VirtualFile root = ReadAction.compute(() -> project.isDisposed()
                    ? null : ProjectFileIndex.getInstance(project).getContentRootForFile(file));
            if (root != null && root.isInLocalFileSystem()) {
                return root.getPath();
            }
        } catch (Exception e) {
            debugException(e);
        }
        return project.isDisposed() ? null : project.getBasePath();
    }

    /** Saving again at the same cursor position within 10 minutes adds nothing (ported from vscode-hackatime). */
    private static synchronized boolean isDuplicateWrite(@NotNull String filePath, @Nullable LineStats lineStats) {
        if (lineStats == null || lineStats.lineNumber == null || lineStats.cursorPosition == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        long[] previous = lastWritePosition.get(filePath);
        boolean duplicate = previous != null
                && previous[0] == lineStats.lineNumber
                && previous[1] == lineStats.cursorPosition
                && now - previous[2] < DUPLICATE_WRITE_MS;
        lastWritePosition.put(filePath, new long[]{lineStats.lineNumber, lineStats.cursorPosition, now});
        return duplicate;
    }

    // ---- external reloads (D41) ----

    public static void externalReloadStarted(@NotNull VirtualFile file) {
        RELOADING_FILES.add(file.getPath());
    }

    public static void externalReloadFinished(@NotNull VirtualFile file, @NotNull Document document) {
        RELOADING_FILES.remove(file.getPath());
        rebaseLineStats(file, document);
    }

    public static boolean isExternalReload(@NotNull VirtualFile file) {
        return RELOADING_FILES.contains(file.getPath());
    }

    /**
     * Takes the document's current line count as the new baseline without counting the difference as anyone's
     * line changes (used for reloads from disk and edits that aren't the user's).
     */
    public static void rebaseLineStats(@NotNull VirtualFile file, @NotNull Document document) {
        LineStats lineStats = new LineStats();
        lineStats.lineCount = document.getLineCount();
        saveLineStats(file, lineStats, false);
    }

    // ---- sending ----

    private static void processHeartbeatQueue() {
        flushHeartbeatQueue(true);
    }

    /** Sends everything queued. {@code waitForResult}: wait for wakatime-cli to learn whether it worked. */
    private static void flushHeartbeatQueue(boolean waitForResult) {
        if (!Hackatime.READY)
            return;
        if (pluginString() == null)
            return;

        // Not logged in yet: keep heartbeats queued (instead of sending them with no key and losing them) so they
        // are delivered as soon as Hackatime Login finishes.
        if (ConfigFile.getApiKey().isEmpty() && !ConfigFile.usingVaultCmd())
            return;

        ArrayList<Heartbeat> aiCoding = new ArrayList<>();
        ArrayList<Heartbeat> other = new ArrayList<>();
        while (true) {
            Heartbeat h = heartbeatsQueue.poll();
            if (h == null)
                break;
            (HeartbeatCategory.AI_CODING.equals(h.category) ? aiCoding : other).add(h);
        }

        // Normal batch: transcript parsing off, so the user's own typing keeps its category (KI-62). The probe ran
        // at startup; on the EDT (shutdown flush) an unprobed CLI just gets no flag.
        if (!other.isEmpty()) {
            boolean optOut = Dependencies.cliSupportsFlag(SYNC_AI_DISABLED_FLAG,
                    !ApplicationManager.getApplication().isDispatchThread());
            sendBatch(other, waitForResult, optOut);
        }
        // Our own "ai coding" heartbeats: without the flag, because hackatime-cli drops every "ai coding" heartbeat
        // when it's set (KI-67: it may read new transcripts during this call).
        if (!aiCoding.isEmpty()) {
            sendBatch(aiCoding, waitForResult, false);
        }
    }

    /** Sends one batch: the first heartbeat as arguments, the rest as --extra-heartbeats on stdin. */
    private static void sendBatch(@NotNull ArrayList<Heartbeat> batch, boolean waitForResult,
            boolean disableTranscriptSync) {
        Heartbeat first = batch.remove(0);
        sendHeartbeat(first, batch, waitForResult, disableTranscriptSync);
    }

    private static void sendHeartbeat(final Heartbeat heartbeat, final ArrayList<Heartbeat> extraHeartbeats,
            boolean waitForResult, boolean disableTranscriptSync) {
        final String[] cmds = buildCliCommand(heartbeat, extraHeartbeats, disableTranscriptSync);
        if (cmds.length == 0) {
            return;
        }
        String json = extraHeartbeats.isEmpty() ? null : toJSON(extraHeartbeats);
        if (json != null) {
            log.debug(json);
        }
        Integer exitCode = runCli(cmds, json, waitForResult);
        if (exitCode == null) {
            return;
        }
        handleCliExit(exitCode);
        deleteTempCopy(heartbeat);
        for (Heartbeat extra : extraHeartbeats) {
            deleteTempCopy(extra);
        }
    }

    /**
     * Runs wakatime-cli. Returns its exit code, or null when not waiting, when it's still running after
     * {@link #CLI_TIMEOUT_SECONDS}, or when it couldn't run. Output is only kept in debug mode (and then logged);
     * otherwise it's discarded, so a full pipe can never block the process.
     * <p>
     * A slow run is never killed: wakatime-cli may be halfway through sending, and a killed process neither finishes
     * the request nor saves the heartbeats to its offline queue, so they'd be lost. It has its own network timeouts.
     * We just stop waiting and handle its exit code (status bar, invalid key) whenever it finishes.
     */
    @Nullable
    private static Integer runCli(@NotNull String[] cmds, @Nullable String stdinJson, boolean waitForResult) {
        log.debug("Executing CLI: " + Arrays.toString(obfuscateKey(cmds)));
        File outputFile = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(cmds).redirectErrorStream(true);
            if (Hackatime.DEBUG && waitForResult) {
                outputFile = FileUtil.createTempFile("hackatime-cli.", ".log", true);
                builder.redirectOutput(outputFile);
            } else {
                builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            }
            final Process proc = builder.start();
            try (BufferedWriter stdin = new BufferedWriter(
                    new OutputStreamWriter(proc.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                if (stdinJson != null) {
                    stdin.write(stdinJson);
                    stdin.write("\n");
                }
            } catch (IOException e) {
                /* ignored because wakatime-cli closes the pipe after receiving \n */
            }
            if (!waitForResult) {
                return null;
            }
            if (!proc.waitFor(CLI_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                log.warn("hackatime-cli is still running after " + CLI_TIMEOUT_SECONDS
                        + " s. Not waiting for it any longer; it keeps running and finishes on its own.");
                // The process still writes to the output file, so it's cleaned up when the process exits, not here.
                final File lateOutputFile = outputFile;
                outputFile = null;
                proc.onExit().thenAccept(finished -> {
                    try {
                        logCliOutput(lateOutputFile);
                        int lateExitCode = finished.exitValue();
                        log.debug("Slow command finished with return value: " + lateExitCode);
                        handleCliExit(lateExitCode);
                    } catch (Exception e) {
                        warnException(e);
                    } finally {
                        if (lateOutputFile != null) {
                            FileUtil.delete(lateOutputFile);
                        }
                    }
                });
                return null;
            }
            int exitCode = proc.exitValue();
            logCliOutput(outputFile);
            log.debug("Command finished with return value: " + exitCode);
            return exitCode;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            warnException(e);
            if (Dependencies.isWindows() && e.toString().contains("Access is denied")) {
                ApplicationManager.getApplication().invokeLater(() -> Messages.showWarningDialog(
                        "Microsoft Defender is blocking Hackatime. Please allow " + Dependencies.getCLILocation()
                                + " to run so Hackatime can upload your coding stats to your dashboard.",
                        "Error"));
            }
            return null;
        } finally {
            if (outputFile != null) {
                FileUtil.delete(outputFile);
            }
        }
    }

    /** Debug mode only: copies wakatime-cli's captured output (null when not captured) into idea.log. */
    private static void logCliOutput(@Nullable File outputFile) throws IOException {
        if (outputFile == null) {
            return;
        }
        String output = FileUtil.loadFile(outputFile, java.nio.charset.StandardCharsets.UTF_8).trim();
        if (!output.isEmpty()) {
            log.debug(output);
        }
    }

    /** Turns wakatime-cli's exit code into the status bar state (and a re-login hint for a rejected key). */
    private static void handleCliExit(int exitCode) {
        switch (exitCode) {
            case 0:
                HackatimeTodayStats.setCliState(HackatimeTodayStats.CliState.OK);
                break;
            case EXIT_API_ERROR:
            case EXIT_BACKOFF:
                // wakatime-cli keeps the heartbeats in its offline queue and sends them later.
                HackatimeTodayStats.setCliState(HackatimeTodayStats.CliState.OFFLINE);
                log.info("Hackatime is unreachable (" + exitCode + "); activity is saved offline and synced later.");
                break;
            case EXIT_CONFIG_PARSE:
                HackatimeTodayStats.setCliState(HackatimeTodayStats.CliState.CONFIG_ERROR);
                log.warn("hackatime-cli couldn't parse " + ConfigFile.getConfigFilePath() + " (103).");
                break;
            case EXIT_INVALID_KEY:
                HackatimeTodayStats.setCliState(HackatimeTodayStats.CliState.INVALID_KEY);
                log.warn("Hackatime rejected the API key (104).");
                notifyInvalidKey();
                break;
            default:
                log.warn("hackatime-cli exited with code " + exitCode + ". See ~/.wakatime/wakatime.log for details.");
                break;
        }
    }

    /** At most once a day: "your key was rejected", with a button to log in again. */
    private static void notifyInvalidKey() {
        long now = System.currentTimeMillis();
        if (now - lastInvalidKeyNoticeMs < INVALID_KEY_NOTICE_INTERVAL_MS) {
            return;
        }
        lastInvalidKeyNoticeMs = now;
        ApplicationManager.getApplication().invokeLater(() -> {
            Project[] open = ProjectManager.getInstance().getOpenProjects();
            Project project = open.length > 0 && !open[0].isDisposed() ? open[0] : null;
            Notification notification = NotificationGroupManager.getInstance().getNotificationGroup("Hackatime")
                    .createNotification("Hackatime",
                            "Hackatime didn't accept your API key, so your coding time isn't being saved right now. "
                                    + "Log in again to fix it.",
                            NotificationType.WARNING);
            notification.addAction(NotificationAction.createSimpleExpiring("Log In…",
                    () -> HackatimeLoginAction.startLogin(project)));
            notification.notify(project);
        });
    }

    private static void deleteTempCopy(@NotNull Heartbeat heartbeat) {
        if (heartbeat.localFile != null) {
            FileUtil.delete(new File(heartbeat.localFile));
        }
    }

    /**
     * Lets hackatime-cli read AI agent transcripts and send them as "ai coding" heartbeats (D42). Called from
     * {@link AiActivitySync} on a pooled thread, only when the user turned on "Sync AI Agent Transcripts".
     * <p>
     * No --alternate-project / --project-folder: hackatime-cli fills those into every transcript heartbeat that lacks
     * a project, which put Claude sessions from other folders into the project open in the IDE (KI-62). Without them,
     * each transcript gets its project from its own files, working directory and git repository.
     */
    public static void syncAiActivity() {
        if (!Hackatime.READY)
            return;
        if (!HackatimeUiStateService.aiTranscriptSyncEnabled())
            return;
        String plugin = pluginString();
        if (plugin == null)
            return;
        String apiKey = ConfigFile.getApiKey();
        if (apiKey.isEmpty() && !ConfigFile.usingVaultCmd())
            return;

        ArrayList<String> cmds = new ArrayList<>();
        cmds.add(Dependencies.getCLILocation());
        cmds.add("--sync-ai-activity");
        cmds.add("--plugin");
        cmds.add(plugin);
        if (!apiKey.isEmpty()) {
            cmds.add("--key");
            cmds.add(apiKey);
        }
        if (Hackatime.METRICS) {
            cmds.add("--metrics");
        }
        String proxy = getBuiltinProxy();
        if (proxy != null) {
            cmds.add("--proxy");
            cmds.add(proxy);
        }
        Integer exitCode = runCli(cmds.toArray(new String[0]), null, true);
        if (exitCode != null) {
            handleCliExit(exitCode);
        }
    }

    /** Extra heartbeats for wakatime-cli's stdin. Keys are mapped by hand to wakatime-cli's names (D14). */
    static String toJSON(ArrayList<Heartbeat> extraHeartbeats) {
        JsonArray array = new JsonArray();

        for (Heartbeat heartbeat : extraHeartbeats) {
            JsonObject h = new JsonObject();

            if (heartbeat.entity != null) {
                h.addProperty("entity", heartbeat.entity);
            }
            if (heartbeat.timestamp != null) {
                h.addProperty("timestamp", heartbeat.timestamp);
            }
            if (heartbeat.isWrite != null) {
                h.addProperty("is_write", heartbeat.isWrite);
            }
            if (heartbeat.lineCount != null) {
                h.addProperty("lines", heartbeat.lineCount);
            }
            if (heartbeat.lineNumber != null) {
                h.addProperty("lineno", heartbeat.lineNumber);
            }
            if (heartbeat.cursorPosition != null) {
                h.addProperty("cursorpos", heartbeat.cursorPosition);
            }
            if (heartbeat.humanLineChanges != null && heartbeat.humanLineChanges != 0) {
                h.addProperty("human_line_changes", heartbeat.humanLineChanges);
            }
            if (heartbeat.aiLineChanges != null && heartbeat.aiLineChanges != 0) {
                h.addProperty("ai_line_changes", heartbeat.aiLineChanges);
            }
            if (heartbeat.isUnsavedFile != null && heartbeat.isUnsavedFile) {
                h.addProperty("is_unsaved_entity", true);
            }
            if (heartbeat.project != null) {
                h.addProperty("alternate_project", heartbeat.project);
            }
            if (heartbeat.projectFolder != null) {
                h.addProperty("project_folder", heartbeat.projectFolder);
            }
            if (heartbeat.category != null) {
                h.addProperty("category", heartbeat.category);
            }
            if (heartbeat.machineName != null) {
                h.addProperty("hostname", heartbeat.machineName);
            }
            if (heartbeat.userAgent != null) {
                h.addProperty("user_agent", heartbeat.userAgent);
            }
            if (heartbeat.language != null) {
                // Same as --alternate-language on the main heartbeat: a fallback when wakatime-cli can't detect the
                // language itself. "language" would override its detection with the file type name ("JAVA" vs "Java").
                h.addProperty("alternate_language", heartbeat.language);
            }
            if (heartbeat.localFile != null) {
                h.addProperty("local_file", heartbeat.localFile);
            }

            array.add(h);
        }
        return GSON.toJson(array);
    }

    private static String[] buildCliCommand(Heartbeat heartbeat, ArrayList<Heartbeat> extraHeartbeats,
            boolean disableTranscriptSync) {
        ArrayList<String> cmds = new ArrayList<String>();
        cmds.add(Dependencies.getCLILocation());
        cmds.add("--plugin");
        String plugin = pluginString();
        if (plugin == null) {
            return new String[0];
        }
        cmds.add(plugin);
        cmds.add("--entity");
        cmds.add(heartbeat.entity);

        if (heartbeat.localFile != null) {
            cmds.add("--local-file");
            cmds.add(heartbeat.localFile);
        }

        cmds.add("--time");
        cmds.add(heartbeat.timestamp.toPlainString());

        String apiKey = ConfigFile.getApiKey();
        if (!apiKey.equals("")) {
            cmds.add("--key");
            cmds.add(apiKey);
        }

        if (heartbeat.lineCount != null) {
            cmds.add("--lines-in-file");
            cmds.add(heartbeat.lineCount.toString());
        }

        if (heartbeat.lineNumber != null) {
            cmds.add("--lineno");
            cmds.add(heartbeat.lineNumber.toString());
        }

        if (heartbeat.cursorPosition != null) {
            cmds.add("--cursorpos");
            cmds.add(heartbeat.cursorPosition.toString());
        }

        if (heartbeat.humanLineChanges != null && heartbeat.humanLineChanges != 0) {
            cmds.add("--human-line-changes");
            cmds.add(heartbeat.humanLineChanges.toString());
        }

        if (heartbeat.aiLineChanges != null && heartbeat.aiLineChanges != 0) {
            cmds.add("--ai-line-changes");
            cmds.add(heartbeat.aiLineChanges.toString());
        }

        if (heartbeat.project != null) {
            cmds.add("--alternate-project");
            cmds.add(heartbeat.project);
        }

        if (heartbeat.projectFolder != null) {
            cmds.add("--project-folder");
            cmds.add(heartbeat.projectFolder);
        }

        if (heartbeat.language != null) {
            cmds.add("--alternate-language");
            cmds.add(heartbeat.language);
        }

        if (heartbeat.isWrite) {
            cmds.add("--write");
        }

        if (heartbeat.isUnsavedFile) {
            cmds.add("--is-unsaved-entity");
        }

        if (heartbeat.category != null && !heartbeat.category.trim().isEmpty()) {
            cmds.add("--category");
            cmds.add(heartbeat.category);
        }

        if (Hackatime.METRICS) {
            cmds.add("--metrics");
        }

        String proxy = getBuiltinProxy();
        if (proxy != null) {
            Hackatime.log.info("built-in proxy will be used: " + maskProxy(proxy));
            cmds.add("--proxy");
            cmds.add(proxy);
        }

        if (disableTranscriptSync) {
            cmds.add(SYNC_AI_DISABLED_FLAG);
        }

        if (extraHeartbeats.size() > 0) {
            cmds.add("--extra-heartbeats");
        }

        return cmds.toArray(new String[0]);
    }

    private static String getMachineName() {
        String hostname = ConfigFile.get("settings", "hostname", false);
        if (hostname != null && !hostname.trim().isEmpty()) {
            return hostname.trim();
        }

        try {
            String host = java.net.InetAddress.getLocalHost().getHostName();
            if (host != null && !host.trim().isEmpty()) {
                return host.trim();
            }
        } catch (Exception ignored) {
        }
        String env = System.getenv("COMPUTERNAME");
        if (env == null || env.isBlank()) {
            env = System.getenv("HOSTNAME");
        }
        return env != null ? env.trim() : null;
    }

    private static String pluginString() {
        if (IDE_NAME == null || IDE_NAME.equals("")) {
            return null;
        }

        // "<ide>/<ver> jetbrains-hackatime/<ver>" (D39), e.g. "pycharm/2025.2 jetbrains-hackatime/1.0.0": one plugin for
        // every JetBrains IDE, while the editor stays the real IDE. wakatime-cli puts "wakatime/<cli> (<os>) <go>" in
        // front. Hackatime's parser only treats a token ending in "-hackatime" as a plugin, so don't rename this to
        // "hackatime-jetbrains": on "ai coding" heartbeats it would then record the IDE as the AI model.
        return IDE_NAME + "/" + IDE_VERSION + " jetbrains-hackatime/" + VERSION;
    }

    /**
     * The IDE's HTTP proxy as a wakatime-cli --proxy URL, or null.
     * HttpConfigurable is deprecated for removal: if a future IDE removes it, the JVM throws a LinkageError the
     * first time it's touched. Catch that and fall back to the standard JVM ProxySelector (which the IDE configures)
     * so heartbeats keep working instead of failing on every send.
     */
    private static String getBuiltinProxy() {
        try {
            return getProxyFromHttpConfigurable();
        } catch (LinkageError e) {
            return getProxyFromProxySelector();
        }
    }

    private static String getProxyFromProxySelector() {
        try {
            java.net.ProxySelector selector = java.net.ProxySelector.getDefault();
            if (selector == null) return null;
            for (java.net.Proxy proxy : selector.select(java.net.URI.create(WEBSITE_URL))) {
                if (proxy.type() == java.net.Proxy.Type.DIRECT
                        || !(proxy.address() instanceof java.net.InetSocketAddress)) {
                    continue;
                }
                java.net.InetSocketAddress address = (java.net.InetSocketAddress) proxy.address();
                String protocol = proxy.type() == java.net.Proxy.Type.SOCKS ? "socks5://" : "https://";
                return protocol + address.getHostString() + (address.getPort() > 0 ? ":" + address.getPort() : "");
            }
        } catch (Exception e) {
            log.debug("Couldn't read the JVM proxy settings: " + e.getMessage());
        }
        return null;
    }

    @SuppressWarnings({"deprecation", "removal"})
    private static String getProxyFromHttpConfigurable() {
        HttpConfigurable config = HttpConfigurable.getInstance();

        if (!config.isHttpProxyEnabledForUrl(WEBSITE_URL))
            return null;

        String host = config.PROXY_HOST;
        if (host != null) {
            String auth = "";
            String protocol = config.PROXY_TYPE_IS_SOCKS ? "socks5://" : "https://";

            String user = null;
            try {
                user = config.getProxyLogin();
                if (user != null) {
                    auth = String.format("%s:%s@", user, config.getPlainProxyPassword());
                }
            } catch (NoSuchMethodError e) {
            }

            String url = protocol + auth + host;
            if (config.PROXY_PORT > 0) {
                url += String.format(":%d", config.PROXY_PORT);
            }

            return url;
        }

        return null;
    }

    public static boolean enoughTimePassed(BigDecimal currentTime) {
        return Hackatime.lastTime.add(FREQUENCY).compareTo(currentTime) < 0;
    }

    public static boolean shouldLogFile(VirtualFile file) {
        if (file == null || file.getUrl().startsWith("mock://")) {
            return false;
        }
        String filePath = file.getPath();
        if (filePath.equals("atlassian-ide-plugin.xml") || filePath.contains("/.idea/workspace.xml")) {
            return false;
        }
        return true;
    }

    public static boolean isAppActive() {
        return KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow() != null;
    }

    public static boolean isProjectInitialized(Project project) {
        if (project == null)
            return true;
        return project.isInitialized();
    }

    public static void setupConfigs() {
        String debug = ConfigFile.get("settings", "debug", false);
        Hackatime.DEBUG = debug != null && debug.trim().equals("true");
        String metrics = ConfigFile.get("settings", "metrics", false);
        Hackatime.METRICS = metrics != null && metrics.trim().equals("true");
    }

    public static void setupStatusBar() {
        String statusBarVal = ConfigFile.get("settings", "status_bar_enabled", false);
        Hackatime.STATUS_BAR = statusBarVal == null || !statusBarVal.trim().equals("false");
        // Repaint now (e.g. "initializing…" or the on/off change), then fetch fresh numbers.
        HackatimeTodayStats.repaintWidgets();
        HackatimeTodayStats.refreshAsync(true);
    }

    /**
     * Applies the cfg's {@code debug} setting to our logger, so {@code log.debug(...)} lines ("Executing CLI", the
     * extra heartbeats JSON, AI attribution) reach idea.log. Without this the platform drops them at its default
     * INFO level. {@code setLevel(LogLevel)} is public API from 2023.1 on.
     */
    public static void setLoggingLevel() {
        log.setLevel(Hackatime.DEBUG ? LogLevel.DEBUG : LogLevel.INFO);
        if (Hackatime.DEBUG) {
            log.debug("Logging level set to DEBUG");
        }
    }

    private static String getLanguage(final VirtualFile file) {
        FileType type = file.getFileType();
        if (type != null)
            return type.getName();
        return null;
    }

    @Nullable
    public static VirtualFile getFile(Document document) {
        if (document == null)
            return null;
        FileDocumentManager instance = FileDocumentManager.getInstance();
        if (instance == null)
            return null;
        VirtualFile file = instance.getFile(document);
        return file;
    }

    /**
     * File shown in {@code editor}: the document's file, or for a diff viewer whose content isn't a file on disk
     * (e.g. a pull-request diff) the file the diff was opened for.
     */
    @Nullable
    public static VirtualFile getEditorFile(@NotNull Editor editor) {
        VirtualFile file = getFile(editor.getDocument());
        if (file == null && editor.getEditorKind() == EditorKind.DIFF && editor instanceof EditorEx) {
            file = ((EditorEx) editor).getVirtualFile();
        }
        return file;
    }

    @Nullable
    public static VirtualFile getCurrentFile(Project project) {
        if (project == null)
            return null;
        Editor editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        if (editor == null)
            return null;
        Document document = editor.getDocument();
        return Hackatime.getFile(document);
    }

    public static Project getProject(Document document) {
        Editor[] editors = EditorFactory.getInstance().getEditors(document);
        if (editors.length > 0) {
            return editors[0].getProject();
        }
        return null;
    }

    @Nullable
    public static Document getCurrentDocument(Project project) {
        if (project == null)
            return null;
        Editor editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        if (editor == null)
            return null;
        return editor.getDocument();
    }


    /**
     * An editor showing this document: the selected one if it does, else any open one, else null. "Save All" saves
     * files in background tabs too; using the selected editor for them gave each saved file the cursor position of
     * the file on screen (e.g. line 129 in a 20-line tsconfig.json).
     */
    @Nullable
    public static Editor editorShowing(@Nullable Document document, @Nullable Project project) {
        if (document == null) {
            return null;
        }
        if (project != null && !project.isDisposed() && project.isInitialized()) {
            Editor selected = FileEditorManager.getInstance(project).getSelectedTextEditor();
            if (selected != null && selected.getDocument() == document) {
                return selected;
            }
        }
        Editor[] editors = project != null
                ? EditorFactory.getInstance().getEditors(document, project)
                : EditorFactory.getInstance().getEditors(document);
        return editors.length > 0 ? editors[0] : null;
    }

    public static LineStats getLineStats(@Nullable Document document, @Nullable Editor editor) {
        if (document != null && (editor == null || editor.getDocument() != document)) {
            editor = editorShowing(document, editor != null ? editor.getProject() : Hackatime.getProject(document));
        }

        if (editor != null) {
            if (document == null) {
                document = editor.getDocument();
            }
            for (Caret caret : editor.getCaretModel().getAllCarets()) {
                LineStats lineStats = new LineStats();
                if (document != null) {
                    lineStats.lineCount = document.getLineCount();
                }
                LogicalPosition position = caret.getLogicalPosition();
                lineStats.lineNumber = position.line + 1;
                lineStats.cursorPosition = position.column + 1;
                if (lineStats.isOK()) {
                    saveLineStats(document, lineStats, true);
                    return lineStats;
                }
            }
        }

        return Hackatime.getLineStats(document);
    }

    public static LineStats getLineStats(@Nullable Document document) {
        if (document != null) {
            LineStats lineStats = new LineStats();
            lineStats.lineCount = document.getLineCount();
            Caret caret = CommonDataKeys.CARET.getData(DataManager.getInstance().getDataContext());
            // The focused caret may belong to another file; then this file has no cursor position.
            if (caret != null && caret.getEditor().getDocument() == document) {
                LogicalPosition position = caret.getLogicalPosition();
                lineStats.lineNumber = position.line + 1;
                lineStats.cursorPosition = position.column + 1;
            }
            saveLineStats(document, lineStats, true);
            return lineStats;
        }

        return Hackatime.getLineStats(Hackatime.getFile(document));
    }

    public static LineStats getLineStats(@Nullable VirtualFile file) {
        Caret caret = CommonDataKeys.CARET.getData(DataManager.getInstance().getDataContext());
        LineStats lineStats = new LineStats();
        if (file != null) {
            Document document = FileDocumentManager.getInstance().getDocument(file);
            if (document != null) {
                lineStats.lineCount = document.getLineCount();
            }
            // Same as above: never take another file's cursor position.
            if (caret != null && (document == null || caret.getEditor().getDocument() != document)) {
                caret = null;
            }
        }

        if (caret != null) {
            LogicalPosition position = caret.getLogicalPosition();
            lineStats.lineNumber = position.line + 1;
            lineStats.cursorPosition = position.column + 1;
            if (lineStats.lineCount == null) {
                Editor editor = caret.getEditor();
                if (editor != null) {
                    Document document = editor.getDocument();
                    if (document != null) {
                        lineStats.lineCount = document.getLineCount();
                    }
                }
            }
        }

        if (lineStats.hasLineCount()) {
            saveLineStats(file, lineStats, true);
            return lineStats;
        }

        if (file == null)
            return new LineStats();

        return Hackatime.lineStatsCache.get(file.getPath());
    }

    public static void saveLineStats(Document document, LineStats lineStats) {
        VirtualFile file = Hackatime.getFile(document);
        saveLineStats(file, lineStats);
    }

    public static void saveLineStats(@Nullable VirtualFile file, LineStats lineStats) {
        saveLineStats(file, lineStats, false);
    }

    public static void saveLineStats(Document document, LineStats lineStats, boolean updateLineChanges) {
        VirtualFile file = Hackatime.getFile(document);
        saveLineStats(file, lineStats, updateLineChanges);
    }

    public static void saveLineStats(@Nullable VirtualFile file, LineStats lineStats,
            boolean updateLineChanges) {
        if (file == null)
            return;
        if (lineStats == null || !lineStats.hasLineCount())
            return;
        // Who is writing right now: an AI agent / accepted AI completion, or the human (D40). Asked of the file's own
        // project, so an agent in another IDE window never claims these lines. Looked up before taking the lock:
        // guessProject needs read access, which must never be awaited while holding Hackatime's monitor.
        boolean byAi = updateLineChanges && AiActivityDetector.forProject(guessProject(file)).attributeToAi();
        storeLineStats(file, lineStats, updateLineChanges, byAi);
    }

    private static synchronized void storeLineStats(@NotNull VirtualFile file, @NotNull LineStats lineStats,
            boolean updateLineChanges, boolean byAi) {
        lineStats.updatedAt = System.currentTimeMillis();
        if (updateLineChanges) {
            updateLineChanges(file, lineStats, byAi);
        }
        Hackatime.lineStatsCache.put(file.getPath(), lineStats);
    }

    private static synchronized void updateLineChanges(@NotNull VirtualFile file, @NotNull LineStats lineStats,
            boolean byAi) {
        String filePath = file.getPath();
        long now = lineStats.updatedAt != null ? lineStats.updatedAt : System.currentTimeMillis();
        LineStats previous = Hackatime.lineStatsCache.get(filePath);
        if (previous == null || previous.lineCount == null) {
            return;
        }

        int delta = lineStats.lineCount - previous.lineCount;
        if (delta == 0)
            return;

        // A big jump within a minute is a copy/paste, not typed lines, so it isn't counted for the human. AI edits
        // keep their full count: an agent writing 100 lines at once really wrote them.
        if (!byAi && delta > 50 && previous.updatedAt != null && Math.abs(now - previous.updatedAt) < 60000) {
            return;
        }

        Map<String, Integer> changes = byAi ? Hackatime.aiLineChanges : Hackatime.humanLineChanges;
        Integer current = changes.get(filePath);
        changes.put(filePath, (current != null ? current : 0) + delta);
    }

    /**
     * An accepted AI completion (Tab): counts the lines it touched as AI lines, at least 1. The line-count delta
     * alone would count a completion that stays on one line as 0 lines (vscode-hackatime has that gap too). The
     * baseline is then reset so the same delta isn't counted again at the next caret event.
     */
    public static void addAiCompletionLines(@NotNull VirtualFile file, @NotNull Document document,
            @NotNull CharSequence inserted) {
        int lines = completionLineCount(inserted);
        if (lines == 0) {
            return;
        }
        synchronized (Hackatime.class) {
            Integer current = Hackatime.aiLineChanges.get(file.getPath());
            Hackatime.aiLineChanges.put(file.getPath(), (current != null ? current : 0) + lines);
        }
        rebaseLineStats(file, document);
    }

    /** Lines an inserted completion touched: 0 for nothing visible, else 1 + its line breaks. */
    static int completionLineCount(@NotNull CharSequence inserted) {
        if (inserted.toString().trim().isEmpty()) {
            return 0;
        }
        int breaks = 0;
        for (int i = 0; i < inserted.length(); i++) {
            char c = inserted.charAt(i);
            if (c == '\n') {
                breaks++;
            } else if (c == '\r' && (i + 1 >= inserted.length() || inserted.charAt(i + 1) != '\n')) {
                breaks++;
            }
        }
        return 1 + breaks;
    }

    /**
     * Takes the file's line changes since its last heartbeat: {human, ai}. Human changes only count when real
     * typing was seen in the file (otherwise they came from something else, e.g. a tool the IDE ran).
     */
    private static synchronized int[] popLineChanges(@NotNull String filePath) {
        Integer human = Hackatime.humanLineChanges.remove(filePath);
        Integer ai = Hackatime.aiLineChanges.remove(filePath);
        Boolean hasHumanTyping = Hackatime.filesWithHumanTyping.remove(filePath);
        int humanCount = Boolean.TRUE.equals(hasHumanTyping) && human != null ? human : 0;
        return new int[]{humanCount, ai != null ? ai : 0};
    }

    public static synchronized void markFileWithHumanTyping(@NotNull VirtualFile file) {
        Hackatime.filesWithHumanTyping.put(file.getPath(), true);
    }

    public static void openDashboardWebsite() {
        BrowserUtil.browse(ConfigFile.getDashboardUrl());
    }

    /**
     * Status bar text for a project window: "initializing", "log in", or this project's + today's time.
     * Empty when the user turned the status bar text off in Hackatime Settings.
     */
    public static String getStatusBarText(@Nullable Project project) {
        if (!Hackatime.STATUS_BAR)
            return "";
        return HackatimeTodayStats.statusBarText(project);
    }

    /** Refresh today's numbers from Hackatime (rate-limited to once a minute; never blocks). */
    public static void updateStatusBarText() {
        HackatimeTodayStats.refreshAsync(false);
    }

    private static String obfuscateKey(String key) {
        String newKey = null;
        if (key != null) {
            newKey = key;
            if (key.length() > 4)
                newKey = "XXXXXXXX-XXXX-XXXX-XXXX-XXXXXXXX" + key.substring(key.length() - 4);
        }
        return newKey;
    }

    private static String[] obfuscateKey(String[] cmds) {
        ArrayList<String> newCmds = new ArrayList<String>();
        String lastCmd = "";
        for (String cmd : cmds) {
            if ("--key".equals(lastCmd))
                newCmds.add(obfuscateKey(cmd));
            else if ("--proxy".equals(lastCmd))
                newCmds.add(maskProxy(cmd));
            else
                newCmds.add(cmd);
            lastCmd = cmd;
        }
        return newCmds.toArray(new String[newCmds.size()]);
    }

    /**
     * A proxy URL that's safe to log: any {@code user:password@} part is replaced with {@code ***@} (KI-54).
     * Works for {@code scheme://user:pass@host:port} and the scheme-less {@code user:pass@host:port}.
     */
    static String maskProxy(String proxy) {
        if (proxy == null)
            return null;
        int hostStart = proxy.indexOf("://");
        hostStart = hostStart < 0 ? 0 : hostStart + 3;
        int pathStart = proxy.indexOf('/', hostStart);
        int authorityEnd = pathStart < 0 ? proxy.length() : pathStart;
        int at = proxy.lastIndexOf('@', authorityEnd - 1);
        if (at < hostStart)
            return proxy;
        return proxy.substring(0, hostStart) + "***" + proxy.substring(at);
    }

    public static void debugException(Exception e) {
        if (!log.isDebugEnabled())
            return;
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String str = e.getMessage() + "\n" + sw.toString();
        log.debug(str);
    }

    public static void warnException(Exception e) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String str = e.getMessage() + "\n" + sw.toString();
        log.warn(str);
    }

    public static void errorException(Exception e) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String str = e.getMessage() + "\n" + sw.toString();
        log.error(str);
    }
}
