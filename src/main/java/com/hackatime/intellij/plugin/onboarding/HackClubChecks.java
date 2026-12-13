package com.hackatime.intellij.plugin.onboarding;

import com.hackatime.intellij.plugin.ConfigFile;
import com.hackatime.intellij.plugin.Hackatime;
import com.hackatime.intellij.plugin.ai.AiPlugins;
import com.intellij.ide.BrowserUtil;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * Checks that keep Hackatime data usable for Hack Club programs (ideas from hackclub/vscode-hackatime):
 * <ul>
 *   <li>cfg settings that hide file/project names, which reviewers need;</li>
 *   <li>the WakaTime plugin enabled next to Hackatime (the same time tracked twice);</li>
 *   <li>projects without a Git repository (wakatime-cli may not name the project right).</li>
 * </ul>
 * Everything is a balloon with actions, never a blocking dialog.
 */
public final class HackClubChecks {

    static final List<String> FORBIDDEN_SETTINGS = List.of("hide_file_names", "hide_project_names");
    private static final String ALERTS_GROUP = "Hackatime Alerts";
    private static final String TITLE = "Hackatime";
    private static final int MAX_FOLDER_DEPTH = 500;
    private static final String GIT_INSTALL_URL = "https://git-scm.com/downloads";

    private static final AtomicBoolean STARTUP_CHECKED = new AtomicBoolean(false);
    /** Project folders already checked for a Git repository in this IDE session. */
    private static final Set<String> CHECKED_FOLDERS = ConcurrentHashMap.newKeySet();

    private HackClubChecks() {
    }

    /** Once per IDE session, off the EDT. */
    public static void runStartupChecks(@NotNull Project project) {
        if (!STARTUP_CHECKED.compareAndSet(false, true)) {
            return;
        }
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            List<String> hidden = findForbiddenSettings(key -> ConfigFile.get("settings", key, false));
            if (!hidden.isEmpty()) {
                warnForbiddenSettings(project, hidden);
            }
            if (AiPlugins.isEnabled(AiPlugins.WAKATIME_PLUGIN_ID)) {
                warnWakaTimePlugin(project);
            }
        });
    }

    // ---- hidden names ----

    /** Keys from {@link #FORBIDDEN_SETTINGS} that are switched on (any value but empty or "false"). */
    static @NotNull List<String> findForbiddenSettings(@NotNull Function<String, String> readSetting) {
        List<String> found = new ArrayList<>();
        for (String key : FORBIDDEN_SETTINGS) {
            String value = readSetting.apply(key);
            if (value != null && !value.trim().isEmpty() && !value.trim().equalsIgnoreCase("false")) {
                found.add(key);
            }
        }
        return found;
    }

    private static void warnForbiddenSettings(@NotNull Project project, @NotNull List<String> keys) {
        String content = "Your " + StringUtil.escapeXmlEntities(ConfigFile.getConfigFilePath()) + " hides names ("
                + StringUtil.escapeXmlEntities(String.join(", ", keys)) + "). Hack Club programs need real file and "
                + "project names to review your time, so hidden activity may not count.";
        Notification notification = group(ALERTS_GROUP).createNotification(TITLE, content, NotificationType.WARNING);
        notification.addAction(NotificationAction.createSimpleExpiring("Show Names Again",
                () -> ApplicationManager.getApplication().executeOnPooledThread(() -> unhideNames(project, keys))));
        notification.addAction(NotificationAction.createSimpleExpiring("Keep Hidden",
                () -> Hackatime.log.warn("User kept settings Hack Club doesn't allow: " + String.join(", ", keys))));
        notifyIfOpen(notification, project);
    }

    private static void unhideNames(@NotNull Project project, @NotNull List<String> keys) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String key : keys) {
            values.put(key, "false");
        }
        try {
            new HackatimeConfigWriter().setSettings(values);
            notifyIfOpen(group("Hackatime").createNotification(TITLE,
                    "Done. File and project names are sent again.", NotificationType.INFORMATION), project);
        } catch (IOException e) {
            Hackatime.warnException(e);
            notifyIfOpen(group("Hackatime").createNotification(TITLE,
                    "Couldn't update " + StringUtil.escapeXmlEntities(ConfigFile.getConfigFilePath()) + ": "
                            + StringUtil.escapeXmlEntities(String.valueOf(e.getMessage())),
                    NotificationType.ERROR), project);
        }
    }

    // ---- WakaTime plugin ----

    private static void warnWakaTimePlugin(@NotNull Project project) {
        Notification notification = group(ALERTS_GROUP).createNotification(TITLE,
                "The WakaTime plugin is enabled too. Both report the same activity, so your time may be tracked "
                        + "twice. Disable WakaTime to keep your Hackatime stats accurate.",
                NotificationType.WARNING);
        notification.addAction(NotificationAction.createSimpleExpiring("Open Plugins",
                () -> {
                    if (!project.isDisposed()) {
                        ShowSettingsUtil.getInstance().showSettingsDialog(project, "Plugins");
                    }
                }));
        notification.addAction(NotificationAction.createSimpleExpiring("Not Now", () -> { }));
        notifyIfOpen(notification, project);
    }

    // ---- Git repository ----

    /**
     * Called for every heartbeat (pooled thread); does real work once per project folder and session. Warns when the
     * folder isn't inside a Git repository and has no .wakatime-project file.
     */
    public static void checkGitRepository(@Nullable Project project, @Nullable String projectName,
                                          @Nullable String folder) {
        if (project == null || project.isDisposed() || folder == null || folder.isEmpty()) {
            return;
        }
        String key;
        try {
            key = folderKey(folder);
            if (!CHECKED_FOLDERS.add(key)) {
                return;
            }
            HackatimeUiStateService ui = HackatimeUiStateService.getInstance();
            if (ui == null || !ui.isGitRepoAlertsEnabled() || ui.isGitRepoAlertDismissed(key)
                    || hasGitOrProjectFile(Path.of(folder))) {
                return;
            }
        } catch (RuntimeException e) {
            // e.g. a remote-development path that isn't valid on this OS: nothing to check locally.
            Hackatime.debugException(e);
            return;
        }
        HackatimeUiStateService ui = HackatimeUiStateService.getInstance();
        boolean gitInstalled = isGitInstalled();
        String name = projectName != null ? projectName : project.getName();

        Notification notification = group("Hackatime").createNotification(TITLE,
                "No Git repository found for <b>" + StringUtil.escapeXmlEntities(name) + "</b>. Without one, "
                        + "Hackatime may not file this time under the right project.",
                NotificationType.INFORMATION);
        if (gitInstalled) {
            notification.addAction(NotificationAction.createSimpleExpiring("Initialize Git Repository",
                    () -> ApplicationManager.getApplication().executeOnPooledThread(
                            () -> initGitRepository(project, folder))));
        } else {
            notification.addAction(NotificationAction.createSimpleExpiring("Install Git",
                    () -> BrowserUtil.browse(GIT_INSTALL_URL)));
        }
        notification.addAction(NotificationAction.createSimpleExpiring("Ignore for This Project",
                () -> ui.dismissGitRepoAlert(key)));
        notification.addAction(NotificationAction.createSimpleExpiring("Don't Warn Again", () -> {
            ui.setGitRepoAlertsEnabled(false);
            notifyIfOpen(group("Hackatime").createNotification(TITLE,
                    "Git repository alerts are off. Turn them back on in the Hackatime menu.",
                    NotificationType.INFORMATION), project);
        }));
        notifyIfOpen(notification, project);
    }

    /** True when {@code folder} or a parent has a .git (folder or worktree file) or a .wakatime-project file. */
    static boolean hasGitOrProjectFile(@NotNull Path folder) {
        Path current = folder.toAbsolutePath().normalize();
        for (int depth = 0; current != null && depth < MAX_FOLDER_DEPTH; depth++) {
            if (Files.exists(current.resolve(".git")) || Files.isRegularFile(current.resolve(".wakatime-project"))) {
                return true;
            }
            current = current.getParent();
        }
        return false;
    }

    /** Same folder → same key (case-insensitive on Windows). */
    static @NotNull String folderKey(@NotNull String folder) {
        String normalized = Path.of(folder).toAbsolutePath().normalize().toString();
        return SystemInfo.isWindows ? normalized.toLowerCase(Locale.ROOT) : normalized;
    }

    private static boolean isGitInstalled() {
        try {
            Process process = new ProcessBuilder("git", "--version")
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroy();
                return true; // it exists, it was just slow
            }
            return process.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    private static void initGitRepository(@NotNull Project project, @NotNull String folder) {
        String error = null;
        try {
            Process process = new ProcessBuilder("git", "init")
                    .directory(new File(folder))
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroy();
                error = "git init took too long.";
            } else if (process.exitValue() != 0) {
                error = "git init failed (exit code " + process.exitValue() + ").";
            }
        } catch (IOException e) {
            error = "Git isn't installed or couldn't start: " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }

        if (error == null) {
            // Let the IDE see the new .git folder (it then offers to register it as a VCS root).
            LocalFileSystem.getInstance().refreshAndFindFileByIoFile(new File(folder, ".git"));
            notifyIfOpen(group("Hackatime").createNotification(TITLE,
                    "Created a Git repository in " + StringUtil.escapeXmlEntities(folder) + ".",
                    NotificationType.INFORMATION), project);
        } else {
            Hackatime.log.warn("Couldn't initialize a Git repository in " + folder + ": " + error);
            notifyIfOpen(group("Hackatime").createNotification(TITLE,
                    "Couldn't create a Git repository: " + StringUtil.escapeXmlEntities(error),
                    NotificationType.ERROR), project);
        }
    }

    // ---- helpers ----

    private static com.intellij.notification.NotificationGroup group(String id) {
        return NotificationGroupManager.getInstance().getNotificationGroup(id);
    }

    private static void notifyIfOpen(@NotNull Notification notification, @NotNull Project project) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!project.isDisposed()) {
                notification.notify(project);
            }
        });
    }
}
