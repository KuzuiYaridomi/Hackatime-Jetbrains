package com.hackatime.intellij.plugin.onboarding;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HackClubChecksTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void flagsHiddenNames() {
        Map<String, String> cfg = Map.of("hide_file_names", "true", "hide_project_names", "false");
        assertEquals(List.of("hide_file_names"), HackClubChecks.findForbiddenSettings(cfg::get));
    }

    @Test
    public void flagsPatternValuesToo() {
        Map<String, String> cfg = Map.of("hide_project_names", ".*secret.*");
        assertEquals(List.of("hide_project_names"), HackClubChecks.findForbiddenSettings(cfg::get));
    }

    @Test
    public void unsetOrFalseIsFine() {
        assertEquals(Collections.emptyList(), HackClubChecks.findForbiddenSettings(key -> null));
        Map<String, String> cfg = Map.of("hide_file_names", " FALSE ", "hide_project_names", "");
        assertEquals(Collections.emptyList(), HackClubChecks.findForbiddenSettings(cfg::get));
    }

    @Test
    public void findsGitRepositoryInParentFolder() throws IOException {
        File repo = tmp.newFolder("repo");
        assertTrue(new File(repo, ".git").mkdir());
        File nested = new File(repo, "src/main");
        assertTrue(nested.mkdirs());
        assertTrue(HackClubChecks.hasGitOrProjectFile(nested.toPath()));
    }

    @Test
    public void wakatimeProjectFileCountsAsNamed() throws IOException {
        File folder = tmp.newFolder("named");
        Files.writeString(new File(folder, ".wakatime-project").toPath(), "my-project\n");
        assertTrue(HackClubChecks.hasGitOrProjectFile(folder.toPath()));
    }

    @Test
    public void plainFolderHasNoRepository() throws IOException {
        File folder = tmp.newFolder("plain");
        // The temp folder could itself sit inside a repository on some machines; only assert when it doesn't.
        if (!HackClubChecks.hasGitOrProjectFile(tmp.getRoot().toPath())) {
            assertFalse(HackClubChecks.hasGitOrProjectFile(folder.toPath()));
        }
    }
}
