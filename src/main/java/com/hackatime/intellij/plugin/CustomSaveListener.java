/* ==========================================================
File:        CustomSaveListener.java
Description: Logs time from document save events.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import com.hackatime.intellij.plugin.ai.AiActivityDetector;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileDocumentManagerListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

/**
 * Saves become write heartbeats; reloads from disk are marked so their changes aren't counted as typing (D41).
 * Registered in plugin.xml (applicationListeners), see D35.
 */
public class CustomSaveListener implements FileDocumentManagerListener {
    @Override
    public void beforeDocumentSaving(Document document) {
        try {
            VirtualFile file = Hackatime.getFile(document);
            if (file == null) return;
            if (FileUtil.pathsEqual(file.getPath(), FileUtil.toSystemIndependentName(ConfigFile.getConfigFilePath()))) {
                // The user edited ~/.wakatime.cfg in the IDE: re-read it once the save is done.
                ApplicationManager.getApplication().invokeLater(ConfigFile::invalidateCache);
            }
            if (!Hackatime.isAppActive()) return;
            Project project = Hackatime.projectFor(file, document);
            // IntelliJ also saves on its own (frame deactivation, idle, before a build). Only an explicit
            // Ctrl+S means "the human is in charge of this file".
            if (CustomActionListener.isExplicitSaveRunning()) {
                Hackatime.markFileWithHumanTyping(file);
                AiActivityDetector.forProject(project).humanTookOver();
            }
            if (!Hackatime.isProjectInitialized(project)) return;
            LineStats lineStats = new LineStats();
            Editor editor = null;
            if (project != null) {
                // The editor of the saved file, not the selected one: "Save All" also saves background tabs.
                editor = Hackatime.editorShowing(document, project);
                lineStats = Hackatime.getLineStats(document, editor);
            }
            Hackatime.appendHeartbeat(file, project, true, lineStats, editor);
        } catch(Exception e) {
            Hackatime.debugException(e);
        }
    }

    @Override
    public void beforeAllDocumentsSaving() {
    }

    @Override
    public void beforeFileContentReload(@NotNull VirtualFile file, @NotNull Document document) {
        Hackatime.externalReloadStarted(file);
    }

    @Override
    public void fileWithNoDocumentChanged(@NotNull VirtualFile file) {
    }

    @Override
    public void fileContentReloaded(@NotNull VirtualFile file, @NotNull Document document) {
        Hackatime.externalReloadFinished(file, document);
    }

    @Override
    public void fileContentLoaded(@NotNull VirtualFile file, @NotNull Document document) {
    }
}
