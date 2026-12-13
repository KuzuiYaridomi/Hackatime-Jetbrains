/* ==========================================================
File:        CustomStatusBar.java
Description: Shows today's total code time in the status bar.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import com.hackatime.intellij.plugin.actions.HackatimeToolbarAction;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.ListPopup;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.wm.StatusBar;
import com.intellij.openapi.wm.StatusBarWidget;
import com.intellij.openapi.wm.StatusBarWidgetFactory;
import com.intellij.openapi.wm.WindowManager;
import com.intellij.util.Consumer;
import org.jetbrains.annotations.*;

import javax.swing.Icon;
import java.awt.event.MouseEvent;

public class CustomStatusBar implements StatusBarWidgetFactory {

    /**
     * Loaded from src/main/resources/icons/. The IDE automatically picks statusBarIcon_dark.svg in dark themes.
     */
    private static final Icon STATUS_BAR_ICON = IconLoader.getIcon("/icons/statusBarIcon.svg", CustomStatusBar.class);

    @NotNull
    @Override
    public String getId() {
        return Hackatime.STATUS_BAR_WIDGET_ID;
    }

    @Nls
    @NotNull
    @Override
    public String getDisplayName() {
        return "Hackatime";
    }

    @Override
    public boolean isAvailable(@NotNull Project project) { return true; }

    @NotNull
    @Override
    public StatusBarWidget createWidget(@NotNull Project project) {
        return new HackatimeStatusBarWidget(project);
    }

    @Override
    public boolean canBeEnabledOn(@NotNull StatusBar statusBar) {
        return true;
    }

    public class HackatimeStatusBarWidget implements StatusBarWidget {
        public final Project project;
        public final StatusBar statusBar;

        @Contract(pure = true)
        public HackatimeStatusBarWidget(Project project) {
            this.project = project;
            this.statusBar = WindowManager.getInstance().getStatusBar(project);
        }

        @NotNull
        @Override
        public String ID() {
            return Hackatime.STATUS_BAR_WIDGET_ID;
        }

        @Nullable
        @Override
        public WidgetPresentation getPresentation() {
            return new StatusBarPresenter(this);
        }

        @Override
        public void install(@NotNull StatusBar statusBar) { }

        @Override
        public void dispose() { }

        private class StatusBarPresenter implements StatusBarWidget.MultipleTextValuesPresentation {
            private final HackatimeStatusBarWidget widget;

            public StatusBarPresenter(HackatimeStatusBarWidget widget) {
                this.widget = widget;
            }

            @Nullable
            @Override
            public ListPopup getPopupStep() {
                // Click: Hackatime menu (log in / switch account, dashboard, settings) and refresh the numbers.
                HackatimeTodayStats.refreshAsync(false);
                return HackatimeToolbarAction.createMenuPopup(SimpleDataContext.getProjectContext(widget.project));
            }

            @Nullable
            @Override
            public String getSelectedValue() { return Hackatime.getStatusBarText(widget.project); }

            @Override
            public @Nullable
            Icon getIcon() {
                return STATUS_BAR_ICON;
            }

            @Nullable
            @Override
            public String getTooltipText() {
                return HackatimeTodayStats.tooltip(widget.project);
            }

            @Nullable
            @Override
            public Consumer<MouseEvent> getClickConsumer() {
                // Not used; use getPopupStep to handle click events
                return null;
            }
        }
    }
}
