package com.hackatime.intellij.plugin;

import com.hackatime.intellij.plugin.ai.AiActivityDetector;
import com.hackatime.intellij.plugin.ai.AiActivitySync;
import com.hackatime.intellij.plugin.ai.AiPlugins;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.AnActionResult;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.ex.AnActionListener;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

import java.util.Set;

/**
 * Watches IDE actions and keystrokes, the strongest signals for who is writing the code:
 * a real keystroke is the human, accepting an inline completion is AI lines, an AI plugin's action is the agent.
 * Registered in plugin.xml (applicationListeners).
 */
public final class CustomActionListener implements AnActionListener {

    private static final Set<String> EXPLICIT_SAVE_ACTIONS = Set.of("SaveAll", "SaveDocument");
    private static volatile int explicitSaveDepth = 0;

    /** True while the user's own Save action runs (not an automatic save). */
    static boolean isExplicitSaveRunning() {
        return explicitSaveDepth > 0;
    }

    @Override
    public void beforeActionPerformed(@NotNull AnAction action, @NotNull AnActionEvent event) {
        try {
            String id = ActionManager.getInstance().getId(action);
            if (id != null && EXPLICIT_SAVE_ACTIONS.contains(id)) {
                explicitSaveDepth++;
            }
            AiPlugins.ActionKind kind = AiPlugins.classify(id, action.getClass().getName());
            AiActivityDetector.forProject(event.getProject()).actionStarted(kind);
            if (Hackatime.DEBUG && kind != AiPlugins.ActionKind.IDE_ACTION) {
                Hackatime.log.debug("AI action started: " + kind + " id=" + id + " class=" + action.getClass().getName());
            }
            AiActivitySync.onActivity();
        } catch (Exception e) {
            Hackatime.debugException(e);
        }
    }

    @Override
    public void afterActionPerformed(@NotNull AnAction action, @NotNull AnActionEvent event,
                                     @NotNull AnActionResult result) {
        try {
            String id = ActionManager.getInstance().getId(action);
            if (id != null && EXPLICIT_SAVE_ACTIONS.contains(id)) {
                explicitSaveDepth = Math.max(0, explicitSaveDepth - 1);
            }
            AiActivityDetector.forProject(event.getProject())
                    .actionFinished(AiPlugins.classify(id, action.getClass().getName()));
        } catch (Exception e) {
            Hackatime.debugException(e);
        }
    }

    @Override
    public void beforeEditorTyping(char c, @NotNull DataContext dataContext) {
        try {
            Editor editor = CommonDataKeys.EDITOR.getData(dataContext);
            if (editor == null) return;
            VirtualFile file = Hackatime.getFile(editor.getDocument());
            if (file != null) {
                // A real key press: whatever lines change in this file now were typed by the human.
                Hackatime.markFileWithHumanTyping(file);
            }
        } catch (Exception e) {
            Hackatime.debugException(e);
        }
    }
}
