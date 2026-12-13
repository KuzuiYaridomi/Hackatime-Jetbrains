/* ==========================================================
File:        Settings.java
Description: Prompts user for api key if it does not exist.
Maintainer:  Hackatime (https://hackatime.hackclub.com)
License:     BSD, see LICENSE for more details.
Based on:    wakatime/jetbrains-wakatime, (c) Alan Hamlett, BSD 3-Clause
===========================================================*/

package com.hackatime.intellij.plugin;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.ValidationInfo;
import com.hackatime.intellij.plugin.actions.HackatimeLoginAction;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.hackatime.intellij.plugin.onboarding.HackatimeConfigWriter;
import com.hackatime.intellij.plugin.onboarding.HackatimeUiStateService;

import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public class Settings extends DialogWrapper {
    private final JPanel panel;
    private final JLabel apiKeyLabel;
    private final JTextField apiKey;
    private final JLabel proxyLabel;
    private final JTextField proxy;
    private final JLabel debugLabel;
    private final JCheckBox debug;
    private final JLabel statusBarLabel;
    private final JCheckBox statusBar;
    private final JCheckBox aiTranscriptSync;
    private final Project project;
    private final JLabel connectedAsLabel;
    private javax.swing.Timer configWatcherTimer;
    private boolean watcherReadPending = false;
    private String lastKnownKey = ConfigFile.getApiKey();

    public Settings(@Nullable Project project) {
        super(project, true);
        this.project = project;
        setTitle("Hackatime Settings");
        setOKButtonText("Save");
        panel = new JPanel();
        panel.setLayout(new GridLayout(0, 2));

        apiKeyLabel = new JLabel("API key:", JLabel.CENTER);
        panel.add(apiKeyLabel);
        apiKey = new JTextField(36);
        apiKey.setText(ConfigFile.getApiKey());
        panel.add(apiKey);

        proxyLabel = new JLabel("Proxy:", JLabel.CENTER);
        panel.add(proxyLabel);
        proxy = new JTextField();
        String p = ConfigFile.get("settings", "proxy", false);
        if (p == null)
            p = "";
        proxy.setText(p);
        panel.add(proxy);

        statusBarLabel = new JLabel("Show Hackatime in status bar:", JLabel.CENTER);
        panel.add(statusBarLabel);
        String statusBarValue = ConfigFile.get("settings", "status_bar_enabled", false);
        statusBar = new JCheckBox();
        statusBar.setSelected(statusBarValue == null || !statusBarValue.trim().toLowerCase().equals("false"));
        panel.add(statusBar);

        debugLabel = new JLabel("Debug:", JLabel.CENTER);
        panel.add(debugLabel);
        String debugValue = ConfigFile.get("settings", "debug", false);
        debug = new JCheckBox();
        debug.setSelected(debugValue != null && debugValue.trim().toLowerCase().equals("true"));
        panel.add(debug);

        HackatimeUiStateService uiState = HackatimeUiStateService.getInstance();
        JLabel aiSyncLabel = new JLabel("Sync AI agent transcripts:", JLabel.CENTER);
        aiSyncLabel.setToolTipText("Let hackatime-cli read Claude Code / Codex sessions and send them as AI coding time");
        panel.add(aiSyncLabel);
        aiTranscriptSync = new JCheckBox();
        aiTranscriptSync.setSelected(uiState != null && uiState.isAiTranscriptSyncEnabled());
        panel.add(aiTranscriptSync);

        String connectedAs = uiState != null ? uiState.getConnectedAs() : null;
        panel.add(new JLabel("Connected as:", JLabel.CENTER));
        connectedAsLabel = new JLabel(connectedAs != null ? connectedAs : "-");
        panel.add(connectedAsLabel);

        JButton reAuthButton = new JButton("Log In to Hackatime (Switch Account)");
        reAuthButton.setOpaque(true);
        reAuthButton.setBackground(new java.awt.Color(59, 130, 246));
        reAuthButton.setForeground(java.awt.Color.WHITE);
        reAuthButton.setBorderPainted(false);
        reAuthButton.setFocusPainted(false);
        reAuthButton.setToolTipText("Closes Settings and opens the Hackatime login page");
        reAuthButton.addActionListener(e -> {
            // Close Settings FIRST, then open the login window. Opening it on top of this modal dialog meant that
            // closing Settings also destroyed the login window (and cancelled the login).
            Project owner = this.project;
            close(CANCEL_EXIT_CODE);
            ApplicationManager.getApplication().invokeLater(() -> HackatimeLoginAction.startLogin(owner));
        });

        panel.add(new JLabel(""));
        panel.add(reAuthButton);
        startConfigWatcher();
        init();
    }

    @Nullable
    @Override
    protected JComponent createCenterPanel() {
        return panel;
    }

    @Override
    protected ValidationInfo doValidate() {
        String key = apiKey.getText().trim();
        if (key.isEmpty()) {
            return null; // not logged in yet - still allow saving proxy/debug/status bar settings
        }
        try {
            UUID.fromString(key.replaceFirst("^waka_", ""));
        } catch (Exception e) {
            return new ValidationInfo("Invalid api key.", apiKey);
        }
        return null;
    }

    @Override
    public void doOKAction() {
        String key = apiKey.getText().trim();
        Map<String, String> values = new LinkedHashMap<>();
        values.put("proxy", singleLine(proxy.getText()));
        values.put("debug", debug.isSelected() ? "true" : "false");
        values.put("status_bar_enabled", statusBar.isSelected() ? "true" : "false");
        HackatimeUiStateService uiState = HackatimeUiStateService.getInstance();
        if (uiState != null) {
            uiState.setAiTranscriptSyncEnabled(aiTranscriptSync.isSelected());
        }
        super.doOKAction();

        // Disk I/O off the EDT (KI-60). HackatimeConfigWriter merges the keys into [settings] and replaces the file
        // atomically, so the shared cfg never ends up half-written (KI-58, golden rule 2).
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            String keyOnDisk = ConfigFile.get("settings", "api_key", false);
            if (!key.isEmpty() && !key.equals(keyOnDisk)) {
                values.put("api_key", key);
            }
            try {
                new HackatimeConfigWriter().setSettings(values);
            } catch (IOException e) {
                Hackatime.log.warn("Couldn't save the Hackatime settings: " + e.getMessage());
                ApplicationManager.getApplication().invokeLater(() -> Messages.showErrorDialog(
                        "Couldn't save the settings to .wakatime.cfg: " + e.getMessage(), "Hackatime"));
                return;
            }
            Hackatime.setupConfigs();
            Hackatime.setLoggingLevel();
            ApplicationManager.getApplication().invokeLater(Hackatime::setupStatusBar);
        });
    }

    /** A cfg value must stay on one line, otherwise it could add or break other keys. */
    private static String singleLine(String text) {
        return text == null ? "" : text.replace("\r", " ").replace("\n", " ").replace("\0", "").trim();
    }

    private void startConfigWatcher() {
        configWatcherTimer = new javax.swing.Timer(1500, e -> {
            if (watcherReadPending) {
                return;
            }
            watcherReadPending = true;
            // Read straight from disk (not ConfigFile's cache) so edits made outside the IDE are noticed. The read
            // runs on a pooled thread, the UI update back on the EDT (KI-60).
            ApplicationManager.getApplication().executeOnPooledThread(() -> {
                String currentKey = ConfigFile.get("settings", "api_key", false);
                boolean cfgExists = new java.io.File(ConfigFile.getConfigFilePath()).exists();
                ApplicationManager.getApplication().invokeLater(() -> {
                    watcherReadPending = false;
                    if (isDisposed()) {
                        return;
                    }
                    applyConfigOnDisk(cfgExists, currentKey);
                }, ModalityState.any());
            });
        });
        configWatcherTimer.start();
    }

    private void applyConfigOnDisk(boolean cfgExists, @Nullable String currentKey) {
        // case 1 below:
        if (!cfgExists || currentKey == null || currentKey.trim().isEmpty()) {
            if (!apiKey.getText().isEmpty()) {
                apiKey.setText("");
                lastKnownKey = "";
                Messages.showWarningDialog(this.project,
                        "The Hackatime configuration file (.wakatime.cfg) was deleted or corrupted outside the IDE!\n"
                                +
                                "Your API key field has been cleared. Please use the button to re-run authentication.",
                        "Configuration Missing");
            }
        }
        // case 2 below:
        else if (!currentKey.equals(lastKnownKey)) {
            lastKnownKey = currentKey;
            ConfigFile.invalidateCache(); // heartbeats must pick up the externally changed key too
            apiKey.setText(currentKey);
        }
    }

    @Override
    public void dispose() {
        if (configWatcherTimer != null) {
            configWatcherTimer.stop();
        }
        super.dispose();
    }

}
