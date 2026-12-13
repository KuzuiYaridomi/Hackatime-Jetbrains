package com.hackatime.intellij.plugin;

import com.hackatime.intellij.plugin.ai.AiActivityDetector;
import com.hackatime.intellij.plugin.ai.AiActivitySync;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerEvent;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

/**
 * Switching editor tabs: the human picked a file, so AI agent mode ends, and the new file gets a heartbeat right away.
 * Registered in plugin.xml (projectListeners).
 */
public final class CustomEditorTabListener implements FileEditorManagerListener {

    private final Project project;

    public CustomEditorTabListener(@NotNull Project project) {
        this.project = project;
    }

    @Override
    public void selectionChanged(@NotNull FileEditorManagerEvent event) {
        try {
            AiActivitySync.onActivity();
            if (!Hackatime.isAppActive() || event.getNewFile() == null) return;
            AiActivityDetector.forProject(project).humanTookOver();
            heartbeatForSelectedEditor(project);
        } catch (Exception e) {
            Hackatime.debugException(e);
        }
    }

    /** Records a heartbeat for the file in the project's selected editor (e.g. when the category just changed). */
    static void heartbeatForSelectedEditor(@NotNull Project project) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed() || !Hackatime.isProjectInitialized(project)) return;
            Editor editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
            if (editor == null) return;
            VirtualFile file = Hackatime.getFile(editor.getDocument());
            if (file == null) return;
            LineStats lineStats = Hackatime.getLineStats(editor.getDocument(), editor);
            Hackatime.appendHeartbeat(file, project, false, lineStats, editor);
        });
    }
}
