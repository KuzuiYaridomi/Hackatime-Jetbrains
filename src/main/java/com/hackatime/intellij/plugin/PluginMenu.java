/* ==========================================================
File:        PluginMenu.java
Description: "Hackatime Settings…" action (Tools → Hackatime, toolbar/status bar menus).
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

public class PluginMenu extends AnAction implements DumbAware {

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        Settings popup = new Settings(project);
        popup.show();
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}
