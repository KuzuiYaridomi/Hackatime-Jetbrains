/* ==========================================================
File:        CustomDocumentListener.java
Description: Logs time from document change events.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import com.hackatime.intellij.plugin.ai.AiActivityDetector;
import com.hackatime.intellij.plugin.ai.AiActivityDetector.ChangeKind;
import com.hackatime.intellij.plugin.ai.AiActivitySync;
import com.hackatime.intellij.plugin.ai.AiPlugins;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.event.BulkAwareDocumentListener;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;

/**
 * Every edit: decide who made it (human / AI agent / accepted AI completion, see {@link AiActivityDetector}), keep
 * the per-file line counts honest, and record a heartbeat.
 */
public class CustomDocumentListener implements BulkAwareDocumentListener.Simple {
    @Override
    public void documentChangedNonBulk(DocumentEvent documentEvent) {
        try {
            Document document = documentEvent.getDocument();
            VirtualFile file = Hackatime.getFile(document);
            if (file == null) return;
            // Terminal output, consoles and in-memory files aren't coding. The new terminal also changes its document
            // from Dispatchers.UI, where touching the read lock is an error (KI-71), so bail out before anything else.
            if (Hackatime.isNonSourceDocument(document, file)) return;
            AiActivitySync.onActivity();

            // Reloaded from disk (git pull, an agent CLI writing the file…): nobody typed this here (D41).
            if (Hackatime.isExternalReload(file)) {
                Hackatime.rebaseLineStats(file, document);
                return;
            }

            Project project = Hackatime.projectFor(file, document);
            String commandName = CommandProcessor.getInstance().getCurrentCommandName();
            ChangeKind kind = AiActivityDetector.forProject(project).onDocumentChange(file.getPath(),
                    documentEvent.getOldFragment(), documentEvent.getNewFragment(), AiPlugins.hasAiCapabilities(),
                    AiPlugins.isAiCommandName(commandName));
            boolean aiChange = kind == ChangeKind.AI_AGENT || kind == ChangeKind.AI_COMPLETION;
            if (Hackatime.DEBUG && kind != ChangeKind.HUMAN) {
                // No file contents: only who made the change and in which command (helps pin down AI plugins, KI-68).
                Hackatime.log.debug("Edit classified as " + kind + " (command: " + commandName + ", +"
                        + documentEvent.getNewLength() + "/-" + documentEvent.getOldLength() + " chars)");
            }

            // A non-AI change while the IDE isn't focused isn't the user's typing: don't count its lines for anyone.
            // AI changes are still tracked, because agents keep working while you look elsewhere.
            if (!aiChange && !Hackatime.isAppActive()) {
                Hackatime.rebaseLineStats(file, document);
                return;
            }

            if (!aiChange && documentEvent.getNewFragment().length() == 1) {
                Hackatime.markFileWithHumanTyping(file);
            }
            if (kind == ChangeKind.AI_COMPLETION) {
                // An accepted completion often stays on one line, so the line-count delta would count 0 AI lines.
                Hackatime.addAiCompletionLines(file, document, documentEvent.getNewFragment());
            }
            if (!Hackatime.isProjectInitialized(project)) return;
            LineStats lineStats = Hackatime.getLineStats(document);
            Hackatime.appendHeartbeat(file, project, false, lineStats);
        } catch(Exception e) {
            Hackatime.debugException(e);
        }
    }
}
