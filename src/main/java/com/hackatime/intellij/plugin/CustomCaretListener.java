/* ==========================================================
File:        CustomCaretListener.java
Description: Logs time from cursor movement events.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.event.CaretEvent;
import com.intellij.openapi.editor.event.CaretListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;

public class CustomCaretListener implements CaretListener {
    @Override
    public void caretPositionChanged(CaretEvent event) {
        // Hackatime.log.debug("caret event");
        try {
            if (!Hackatime.isAppActive()) return;
            Editor editor = event.getEditor();
            if (Hackatime.isConsoleEditor(editor)) return;
            Document document = editor.getDocument();
            VirtualFile file = Hackatime.getEditorFile(editor);
            if (file == null) return;
            Project project = editor.getProject();
            if (!Hackatime.isProjectInitialized(project)) return;
            ApplicationManager.getApplication().invokeLater(new Runnable() {
                public void run() {
                    LineStats lineStats = Hackatime.getLineStats(document, editor);
                    Hackatime.appendHeartbeat(file, project, false, lineStats, editor);
                }
            });
        } catch(Exception e) {
            Hackatime.debugException(e);
        }
    }
}
