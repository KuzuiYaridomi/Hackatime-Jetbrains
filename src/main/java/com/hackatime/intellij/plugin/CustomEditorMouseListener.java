/* ==========================================================
File:        CustomEditorMouseListener.java
Description: Logs time from mouse click events.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.event.EditorMouseEvent;
import com.intellij.openapi.editor.event.EditorMouseListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;

public class CustomEditorMouseListener implements EditorMouseListener {
    @Override
    public void mousePressed(EditorMouseEvent editorMouseEvent) {
        // Hackatime.log.debug("mousePressed event");
        try {
            if (!Hackatime.isAppActive()) return;
            if (Hackatime.isConsoleEditor(editorMouseEvent.getEditor())) return;
            Document document = editorMouseEvent.getEditor().getDocument();
            VirtualFile file = Hackatime.getEditorFile(editorMouseEvent.getEditor());
            if (file == null) return;
            Project project = editorMouseEvent.getEditor().getProject();
            if (!Hackatime.isProjectInitialized(project)) return;
            ApplicationManager.getApplication().invokeLater(new Runnable() {
                public void run() {
                    LineStats lineStats = Hackatime.getLineStats(document, editorMouseEvent.getEditor());
                    Hackatime.appendHeartbeat(file, project, false, lineStats, editorMouseEvent.getEditor());
                }
            });
        } catch(Exception e) {
            Hackatime.debugException(e);
        }
    }

    @Override
    public void mouseClicked(EditorMouseEvent editorMouseEvent) {
    }

    @Override
    public void mouseReleased(EditorMouseEvent editorMouseEvent) {
    }

    @Override
    public void mouseEntered(EditorMouseEvent editorMouseEvent) {
    }

    @Override
    public void mouseExited(EditorMouseEvent editorMouseEvent) {
    }
}
