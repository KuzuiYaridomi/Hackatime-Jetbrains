package com.hackatime.intellij.plugin.actions;

import com.hackatime.intellij.plugin.HackatimeTodayStats;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.popup.ListPopup;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Component;
import java.awt.event.InputEvent;

/**
 * Clock button in the main toolbar (top of the IDE). Click: Hackatime menu (log in / switch account,
 * dashboard, settings). Tooltip: today's coding time for this project and overall.
 */
public final class HackatimeToolbarAction extends AnAction implements DumbAware {

    /** id of the &lt;group&gt; in plugin.xml that holds the menu entries */
    public static final String MENU_GROUP_ID = "Hackatime.Menu";

    @Override
    public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setDescription(HackatimeTodayStats.tooltip(e.getProject()));
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        ListPopup popup = createMenuPopup(e.getDataContext());
        if (popup == null) {
            return;
        }
        InputEvent input = e.getInputEvent();
        Component source = input != null ? input.getComponent() : null;
        if (source != null && source.isShowing()) {
            popup.showUnderneathOf(source);
        } else {
            popup.showInBestPositionFor(e.getDataContext());
        }
    }

    /** The Hackatime menu as a popup (also used by the status bar widget). */
    public static @Nullable ListPopup createMenuPopup(@NotNull DataContext dataContext) {
        AnAction group = ActionManager.getInstance().getAction(MENU_GROUP_ID);
        if (!(group instanceof ActionGroup)) {
            return null;
        }
        Project project = dataContext.getData(com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT);
        String title = "Hackatime · " + HackatimeTodayStats.statusBarText(project);
        return JBPopupFactory.getInstance().createActionGroupPopup(
                title, (ActionGroup) group, dataContext, JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true);
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}
