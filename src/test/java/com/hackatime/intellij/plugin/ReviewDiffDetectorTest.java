package com.hackatime.intellij.plugin;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ReviewDiffDetectorTest {

    @Test
    public void pullAndMergeRequestDiffsAreReviews() {
        assertTrue(ReviewDiffDetector.isReviewFile("org.jetbrains.plugins.github.pullrequest.GHPRDiffVirtualFile",
                "Diff for Pull Request #177"));
        assertTrue(ReviewDiffDetector.isReviewFile("some.other.DiffFile", "Diff for Pull Request #3"));
        assertTrue(ReviewDiffDetector.isReviewFile("org.jetbrains.plugins.gitlab.mergerequest.GitLabMergeRequestDiffFile",
                "!12 diff"));
    }

    @Test
    public void localDiffsAndCommitDiffsAreNot() {
        assertFalse(ReviewDiffDetector.isReviewFile("com.intellij.diff.editor.ChainDiffVirtualFile", "Diff"));
        assertFalse(ReviewDiffDetector.isReviewFile("com.intellij.openapi.vcs.changes.ui.ChangesViewDiffVirtualFile",
                "Local Changes"));
        assertFalse(ReviewDiffDetector.isReviewFile(null, null));
    }
}
