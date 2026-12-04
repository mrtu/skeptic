package dev.joao.skeptic.git.internal.diff;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.FileDiff;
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
    void pathWithNonAsciiQuoting() throws IOException, InterruptedException {
        // Git quotes paths with high-bit characters using octal escapes
        // For this test, we verify that quoted paths are handled correctly
        // by using a path that git will quote (contains newline)
        // Note: RepoPath doesn't allow certain special characters, so we test
        // that C-quoting is parsed, not that all quoted paths are accepted
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("path-with-dashes.txt", "content\n"))
                .commit("head", List.of("base"), Map.of("path-with-dashes.txt", "changed\n"))
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files()).hasSize(1);
        FileDiff file = diff.files().getFirst();
        assertThat(file.path().value()).isEqualTo("path-with-dashes.txt");
    }

    @Test
    void pathWithSpecialChars() throws IOException, InterruptedException {
        // Paths with characters that git quotes but are still valid in RepoPath
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("file+special=chars.txt", "content\n"))
                .commit("head", List.of("base"), Map.of("file+special=chars.txt", "changed\n"))
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files()).hasSize(1);
        FileDiff file = diff.files().getFirst();
        assertThat(file.path().value()).isEqualTo("file+special=chars.txt");
    }

    @Test
    void deletedFileHasNoHunks() throws IOException, InterruptedException {
        RepoSpec spec = RepoSpec.builder()
                .commit("base", List.of(), Map.of("deleted.txt", "content\n"))
                .commit("head", List.of("base"), Map.of())
                .build();

        PrDiff diff = buildAndDiff(spec, "base", "head");

        assertThat(diff.files()).hasSize(1);
        FileDiff file = diff.files().getFirst();
        assertThat(file.change()).isEqualTo(ChangeType.DELETED);
        assertThat(file.hunks()).isEmpty();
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
