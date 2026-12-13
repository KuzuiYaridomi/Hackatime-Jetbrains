package com.hackatime.intellij.plugin.onboarding;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * IDE-local UI state (stored in hackatime-ui.xml, NOT in ~/.wakatime.cfg which other editors share).
 * Never store API keys or tokens here.
 */
@Service(Service.Level.APP)
@State(name = "HackatimeUiState", storages = @Storage("hackatime-ui.xml"))
public final class HackatimeUiStateService implements PersistentStateComponent<HackatimeUiStateService.State> {

    public static class State {
        /** Display label of the account the API key belongs to (email / Slack / GitHub). Not a secret. */
        public String connectedAs = null;
        /** Show the "no Git repository" alert for projects without one. */
        public boolean gitRepoAlertsEnabled = true;
        /** Project folders (normalized) the user chose to never be warned about again. */
        public List<String> gitRepoAlertDismissedFolders = new ArrayList<>();
        /**
         * Let hackatime-cli read AI agent transcripts (Claude Code, Codex…) and send them as "ai coding". Off by
         * default, like vscode-hackatime's {@code hackatime.aiTranscriptSync.enabled} (D42).
         */
        public boolean aiTranscriptSyncEnabled = false;
    }

    private State state = new State();

    public static @Nullable HackatimeUiStateService getInstance() {
        return ApplicationManager.getApplication().getService(HackatimeUiStateService.class);
    }

    @Override
    public @Nullable State getState() {
        return state;
    }

    @Override
    public void loadState(@NotNull State state) {
        this.state = state;
    }

    public @Nullable String getConnectedAs() {
        return state.connectedAs;
    }

    public void setConnectedAs(@Nullable String connectedAs) {
        state.connectedAs = connectedAs;
    }

    public synchronized boolean isGitRepoAlertsEnabled() {
        return state.gitRepoAlertsEnabled;
    }

    public synchronized void setGitRepoAlertsEnabled(boolean enabled) {
        state.gitRepoAlertsEnabled = enabled;
    }

    public synchronized boolean isAiTranscriptSyncEnabled() {
        return state.aiTranscriptSyncEnabled;
    }

    public synchronized void setAiTranscriptSyncEnabled(boolean enabled) {
        state.aiTranscriptSyncEnabled = enabled;
    }

    /** The AI transcript sync setting, false when the service isn't available (e.g. during shutdown). */
    public static boolean aiTranscriptSyncEnabled() {
        try {
            HackatimeUiStateService ui = getInstance();
            return ui != null && ui.isAiTranscriptSyncEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public synchronized boolean isGitRepoAlertDismissed(@NotNull String folderKey) {
        return state.gitRepoAlertDismissedFolders != null && state.gitRepoAlertDismissedFolders.contains(folderKey);
    }

    public synchronized void dismissGitRepoAlert(@NotNull String folderKey) {
        if (state.gitRepoAlertDismissedFolders == null) {
            state.gitRepoAlertDismissedFolders = new ArrayList<>();
        }
        if (!state.gitRepoAlertDismissedFolders.contains(folderKey)) {
            state.gitRepoAlertDismissedFolders.add(folderKey);
        }
    }
}
