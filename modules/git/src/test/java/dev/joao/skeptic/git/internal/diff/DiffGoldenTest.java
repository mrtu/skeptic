package dev.joao.skeptic.git.internal.diff;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.git.internal.RepoBuilder;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Golden tests for edge cases in diff parsing: renames with edits, binary files, mode changes,
 * paths with special characters.
 */
class DiffGoldenTest {
    @TempDir
    Path tempDir;

    @Test
    void renameWithEdits() throws IOException, InterruptedException {
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("old/File.java", "line 1\nline 2\nline 3\n"))
                .commit("head", List.of("base"), Map.of("new/File.java", "line 1\nline 2 edited\nline 3\n"))
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files()).hasSize(1);
        FileDiff file = diff.files().getFirst();
        assertThat(file.change()).isEqualTo(ChangeType.RENAMED);
        assertThat(file.basePath()).contains(RepoPath.of("old/File.java"));
        assertThat(file.headPath()).contains(RepoPath.of("new/File.java"));
        assertThat(file.similarity()).isGreaterThanOrEqualTo(50);
        assertThat(file.hunks()).isNotEmpty();
    }

    @Test
    void binaryFile() throws IOException, InterruptedException {
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("image.png", "PNG\0binary\0data"))
                .commit("head", List.of("base"), Map.of("image.png", "PNG\0different\0binary"))
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files()).hasSize(1);
        FileDiff file = diff.files().getFirst();
        assertThat(file.binary()).isTrue();
        assertThat(file.hunks()).isEmpty();
    }

    @Test
    void noNewlineAtEndOfFile() throws IOException, InterruptedException {
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("file.txt", "line 1\nline 2\n"))
                .commit("head", List.of("base"), Map.of("file.txt", "line 1\nline 2"))
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files()).hasSize(1);
        FileDiff file = diff.files().getFirst();
        assertThat(file.hunks()).hasSize(1);
        assertThat(file.hunks().getFirst().lines().getLast().noNewlineAtEnd()).isTrue();
    }

    @Test
    void modeChange() throws IOException, InterruptedException {
        RepoSpec spec = RepoSpec.builder()
                .commit(
                        "base",
                        List.of(),
                        Map.of("script.sh", "#!/bin/sh\necho hello\n"),
                        Map.of("script.sh", "100644"))
                .commit(
                        "head",
                        List.of("base"),
                        Map.of("script.sh", "#!/bin/sh\necho hello\n"),
                        Map.of("script.sh", "100755"))
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files()).hasSize(1);
        FileDiff file = diff.files().getFirst();
        assertThat(file.change()).isEqualTo(ChangeType.MODIFIED);
        assertThat(file.baseMode()).contains("100644");
        assertThat(file.headMode()).contains("100755");
    }

    @Test
    void pathWithSpaces() throws IOException, InterruptedException {
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("my file.txt", "content\n"))
                .commit("head", List.of("base"), Map.of("my file.txt", "changed\n"))
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files()).hasSize(1);
        FileDiff file = diff.files().getFirst();
        assertThat(file.path().value()).isEqualTo("my file.txt");
    }

    @Test
    void quotedPathsThroughRealGit() throws IOException, InterruptedException {
        // git quotes each of these paths in the diff header and on the ---/+++ lines
        Map<String, String> base = Map.of(
                "café.txt", "one\n",
                "t\tab.txt", "tab\n",
                "q\"t.txt", "quote\n",
                "x b/c.txt", "space\n",
                "dir/😀.txt", "emoji\n");
        Map<String, String> head = Map.of(
                "café.txt", "one changed\n",
                "t\tab.txt", "tab changed\n",
                "q\"t.txt", "quote changed\n",
                "x b/c.txt", "space changed\n",
                "dir/😀.txt", "emoji changed\n");
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), base)
                .commit("head", List.of("base"), head)
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files()).hasSize(5);
        for (String path : base.keySet()) {
            String before = base.get(path).strip();
            String after = head.get(path).strip();
            assertThat(diff.file(RepoPath.of(path)))
                    .as(path)
                    .contains(new FileDiff(
                            ChangeType.MODIFIED,
                            Optional.of(RepoPath.of(path)),
                            Optional.of(RepoPath.of(path)),
                            Optional.of("100644"),
                            Optional.of("100644"),
                            0,
                            false,
                            List.of(new Hunk(
                                    1, 1, 1, 1, List.of(DiffLine.removed(1, before), DiffLine.added(1, after))))));
        }
    }

    @Test
    void renamedNonAsciiFileThroughRealGit() throws IOException, InterruptedException {
        String body = "l1\nl2\nl3\nl4\n";
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("café.txt", body))
                .commit("head", List.of("base"), Map.of("naïve dir b/naïve.txt", body))
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files())
                .containsExactly(new FileDiff(
                        ChangeType.RENAMED,
                        Optional.of(RepoPath.of("café.txt")),
                        Optional.of(RepoPath.of("naïve dir b/naïve.txt")),
                        Optional.empty(),
                        Optional.empty(),
                        100,
                        false,
                        List.of()));
    }

    @Test
    void headerOnlyEntriesUnderABDirectoryThroughRealGit() throws IOException, InterruptedException {
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("x b/img.png", "PNG\0one", "x b/keep.txt", "k\n"))
                .commit("head", List.of("base"), Map.of("x b/img.png", "PNG\0two", "x b/keep.txt", "k\n", "x b/e", ""))
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files())
                .extracting(f -> f.path().value(), FileDiff::change, FileDiff::binary)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("x b/e", ChangeType.ADDED, false),
                        org.assertj.core.groups.Tuple.tuple("x b/img.png", ChangeType.MODIFIED, true));
    }

    @Test
    void deletedFileCarriesItsRemovedLines() throws IOException, InterruptedException {
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("deleted.txt", "one\ntwo\nthree\n", "kept.txt", "k\n"))
                .commit("head", List.of("base"), Map.of("kept.txt", "k\n"))
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files())
                .containsExactly(new FileDiff(
                        ChangeType.DELETED,
                        Optional.of(RepoPath.of("deleted.txt")),
                        Optional.empty(),
                        Optional.of("100644"),
                        Optional.empty(),
                        0,
                        false,
                        List.of(new Hunk(
                                1,
                                3,
                                0,
                                0,
                                List.of(
                                        DiffLine.removed(1, "one"),
                                        DiffLine.removed(2, "two"),
                                        DiffLine.removed(3, "three"))))));
    }

    private PrDiff buildAndDiff(RepoSpec spec, String baseName, String headName)
            throws IOException, InterruptedException {
        Path repoPath = tempDir.resolve("repo-" + System.nanoTime());
        Map<String, CommitSha> shas = RepoBuilder.at(repoPath).build(spec);

        GitModule module = new GitModule(ProcessRunners.jdk());
        DiffSource diffs = module.diffs(repoPath);

        return diffs.diff(shas.get(baseName), shas.get(headName));
    }
}
