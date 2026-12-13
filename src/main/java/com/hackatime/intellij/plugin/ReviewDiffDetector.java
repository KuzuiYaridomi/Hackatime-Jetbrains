package com.hackatime.intellij.plugin;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorKind;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.util.Locale;

/**
 * "code reviewing" = reading or commenting a pull/merge request diff, like vscode-hackatime's {@code pr:} rule (D47).
 * A local git diff, the commit dialog's diff or a standalone diff window is not a review: that's "coding".
 */
final class ReviewDiffDetector {

    /** Class-name fragments of the pull/merge-request diff tabs (GitHub, GitLab, Space… collaboration plugins). */
    private static final String[] REVIEW_FILE_CLASSES = {"GHPR", "PullRequest", "MergeRequest", "GitLabMR"};
    /** Tab title prefixes of the same tabs ("Diff for Pull Request #177"). */
    private static final String[] REVIEW_FILE_NAMES = {"diff for pull request", "pull request", "merge request"};

    private ReviewDiffDetector() {
    }

    /** True when {@code editor} is a diff editor inside a pull/merge request diff tab of {@code project}. */
    static boolean isReviewDiff(@Nullable Project project, @Nullable Editor editor) {
        if (project == null || editor == null || project.isDisposed() || editor.getEditorKind() != EditorKind.DIFF) {
            return false;
        }
        JComponent component = editor.getComponent();
        for (FileEditor fileEditor : FileEditorManager.getInstance(project).getAllEditors()) {
            JComponent tab = fileEditor.getComponent();
            if (tab != null && SwingUtilities.isDescendingFrom(component, tab)) {
                VirtualFile file = fileEditor.getFile();
                return file != null && isReviewFile(file.getClass().getName(), file.getName());
            }
        }
        return false;
    }

    /** Pure matcher for the tab's virtual file (unit-tested). */
    static boolean isReviewFile(@Nullable String className, @Nullable String name) {
        if (className != null) {
            for (String fragment : REVIEW_FILE_CLASSES) {
                if (className.contains(fragment)) {
                    return true;
                }
            }
        }
        if (name != null) {
            String lower = name.toLowerCase(Locale.ROOT).trim();
            for (String prefix : REVIEW_FILE_NAMES) {
                if (lower.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }
}
