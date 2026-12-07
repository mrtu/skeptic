package dev.joao.skeptic.ai.rundir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * F6-3: a pre-flight run directory is deleted after the run, read-only directories included, without following a
 * symbolic link out of it.
 */
class RunDirectoryDeletionTest {
    @TempDir
    Path temp;

    @Test
    void deletesTheTreeAndOnlyTheLinksInIt() throws IOException {
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Path kept = Files.writeString(outside.resolve("kept.txt"), "not the run's");
        Path run = temp.resolve("runs/preflight-1");
        Path skill = Files.createDirectories(run.resolve("config/skills/code-review"));
        Files.writeString(skill.resolve("SKILL.md"), "skill");
        Files.setPosixFilePermissions(skill, PosixFilePermissions.fromString("r-x------"));
        Files.createDirectories(run.resolve("work"));
        Files.createSymbolicLink(run.resolve("work/escape"), outside);
        Files.createSymbolicLink(run.resolve("work/file-escape"), kept);

        RunDirectories.delete(run);

        assertThat(run).doesNotExist();
        assertThat(temp.resolve("runs")).isEmptyDirectory();
        assertThat(kept).hasContent("not the run's");
    }

    @Test
    void aMissingDirectoryIsNotAnError() throws IOException {
        RunDirectories.delete(temp.resolve("never-made"));

        assertThat(temp).isEmptyDirectory();
    }

    @Test
    void aRunDirectoryThatIsALinkIsRefused() throws IOException {
        Path real = Files.createDirectories(temp.resolve("real"));
        Files.writeString(real.resolve("file"), "x");
        Path link = Files.createSymbolicLink(temp.resolve("link"), real);

        assertThatThrownBy(() -> RunDirectories.delete(link)).isInstanceOf(IOException.class);
        assertThat(real.resolve("file")).exists();
    }
}
