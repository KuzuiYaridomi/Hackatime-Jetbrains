package com.hackatime.intellij.plugin.actions;

import com.hackatime.intellij.plugin.ConfigFile;
import com.hackatime.intellij.plugin.Dependencies;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;

/**
 * Opens one of wakatime-cli's files in the editor: {@link Config} (~/.wakatime.cfg) or {@link Log}
 * (wakatime-cli's log, the first place to look when time doesn't show up).
 */
public abstract class HackatimeOpenFileAction extends AnAction implements DumbAware {

    /** The file to open. Called off the EDT. */
    protected abstract @Nullable File targetFile();

    /** Shown when the file doesn't exist yet. */
    protected abstract @NotNull String missingMessage();

    @Override
    public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setEnabled(e.getProject() != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null) return;
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            File file = targetFile();
            VirtualFile virtualFile = file != null && file.isFile()
                    ? LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file) : null;
            ApplicationManager.getApplication().invokeLater(() -> {
                if (project.isDisposed()) return;
                if (virtualFile != null) {
                    FileEditorManager.getInstance(project).openFile(virtualFile, true);
                } else {
                    NotificationGroupManager.getInstance().getNotificationGroup("Hackatime").createNotification(
                            "Hackatime", StringUtil.escapeXmlEntities(missingMessage()),
                            NotificationType.INFORMATION).notify(project);
                }
            });
        });
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    /** Tools → Hackatime → Open Config File. */
    public static final class Config extends HackatimeOpenFileAction {
        @Override
        protected @Nullable File targetFile() {
            return new File(ConfigFile.getConfigFilePath());
        }

        @Override
        protected @NotNull String missingMessage() {
            return "There's no " + ConfigFile.getConfigFilePath() + " yet. Log in to Hackatime to create it.";
        }
    }

    /** Tools → Hackatime → Open Log File. */
    public static final class Log extends HackatimeOpenFileAction {
        @Override
        protected @Nullable File targetFile() {
            String custom = ConfigFile.get("settings", "log_file", false);
            if (custom != null && !custom.trim().isEmpty()) {
                return new File(custom.trim());
            }
            // wakatime-cli logs next to its binary folder: ~/.wakatime/wakatime.log (or under $WAKATIME_HOME).
            File inResources = new File(Dependencies.getResourcesLocation(), "wakatime.log");
            File inSubfolder = new File(new File(Dependencies.getResourcesLocation(), ".wakatime"), "wakatime.log");
            return !inResources.isFile() && inSubfolder.isFile() ? inSubfolder : inResources;
        }

        @Override
        protected @NotNull String missingMessage() {
            return "hackatime-cli hasn't written a log yet. It appears after the first heartbeats are sent.";
        }
    }
}
