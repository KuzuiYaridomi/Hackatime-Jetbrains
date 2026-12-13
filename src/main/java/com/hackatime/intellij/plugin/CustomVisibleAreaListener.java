/* ==========================================================
File:        CustomEditorMouseMotionListener.java
Description: Logs time from mouse motion events.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.event.VisibleAreaEvent;
import com.intellij.openapi.editor.event.VisibleAreaListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;

import java.awt.*;

public class CustomVisibleAreaListener implements VisibleAreaListener {
    @Override
    public void visibleAreaChanged(VisibleAreaEvent visibleAreaEvent) {
        // Hackatime.log.debug("visibleAreaChanged event");
        try {
            if (!didChange(visibleAreaEvent)) return;
            if (!Hackatime.isAppActive()) return;
            Editor editor = visibleAreaEvent.getEditor();
            if (Hackatime.isConsoleEditor(editor)) return;
            Document document = editor.getDocument();
            VirtualFile file = Hackatime.getEditorFile(editor);
            if (file == null) return;
            Project project = editor.getProject();
            if (!Hackatime.isProjectInitialized(project)) return;
            LineStats lineStats = Hackatime.getLineStats(document, editor);
            Hackatime.appendHeartbeat(file, project, false, lineStats, editor);
        } catch(Exception e) {
            Hackatime.debugException(e);
        }
    }

    private boolean didChange(VisibleAreaEvent visibleAreaEvent) {
        Rectangle oldRect = visibleAreaEvent.getOldRectangle();
        if (oldRect == null) return true;
        Rectangle newRect = visibleAreaEvent.getNewRectangle();
        if (newRect == null) return false;
        return newRect.x != oldRect.x || newRect.y != oldRect.y;
    }
}
