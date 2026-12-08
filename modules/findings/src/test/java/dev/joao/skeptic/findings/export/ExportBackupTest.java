package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An export keeps the bytes it replaced in {@code .skeptic-backups/} next to the review file, where the user can find
 * them (wave M2b review, E-1). An export job has no run directory, so nothing else keeps them.
 */
class ExportBackupTest {
    @TempDir
    Path dir;

    private ExportFixture f;

    @AfterEach
    void close() {
        if (f != null) {
            f.close();
        }
    }

    private Path backups() {
        return dir.resolve(ExportBackups.DIRECTORY);
    }

    @Test
    void anExportKeepsTheBytesItReplacedNamedForItsJob() throws IOException {
        f = new ExportFixture(dir);
        recorded(f.edits.voidFinding(f.key("301-W1"), "Not a problem", "joao"));
        JobId job = f.job();

        assertThat(f.exporter(new DocumentedRulesLint()).export(ExportRequest.humanPass(PR, f.reviewFile, job)))
                .isInstanceOf(ExportResult.Exported.class);

        Path backup = backups().resolve("pr_301_review." + job.value() + ".md");
        assertThat(Files.readString(backup)).isEqualTo(f.fixtureText());
        assertThat(f.fileText()).isNotEqualTo(f.fixtureText());
    }

    @Test
    void anExportThatWritesNothingKeepsNoBackup() throws IOException {
        f = new ExportFixture(dir);
        recorded(f.edits.voidFinding(f.key("301-W1"), "Not a problem", "joao"));
        ExportLint editsTheFile = (file, pr, skill, previous) -> {
            if (previous.isPresent()) {
                try {
                    Files.writeString(f.reviewFile, "changed\n");
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
            return LintResult.passed("ok");
        };

        assertThat(f.exporter(editsTheFile).export(ExportRequest.humanPass(PR, f.reviewFile, f.job())))
                .isInstanceOf(ExportResult.Conflict.class);

        assertThat(backupNames()).isEmpty();
    }

    @Test
    void onlyTheNewestBackupsOfAFileAreKept() throws IOException {
        f = new ExportFixture(dir);
        Files.createDirectories(backups());
        for (int i = 0; i < ExportBackups.KEPT + 3; i++) {
            Files.writeString(backups().resolve("pr_301_review.01J%023d.md".formatted(i)), "old " + i);
        }
        Files.writeString(backups().resolve("pr_999_review.01J000000000000000000000000.md"), "another file's");
        recorded(f.edits.voidFinding(f.key("301-W1"), "Not a problem", "joao"));
        JobId job = f.job();

        f.exporter(new DocumentedRulesLint()).export(ExportRequest.humanPass(PR, f.reviewFile, job));

        assertThat(backupNames())
                .hasSize(ExportBackups.KEPT + 1)
                .contains("pr_301_review." + job.value() + ".md", "pr_999_review.01J000000000000000000000000.md")
                .doesNotContain("pr_301_review.01J%023d.md".formatted(3));
    }

    private java.util.List<String> backupNames() throws IOException {
        if (!Files.isDirectory(backups())) {
            return java.util.List.of();
        }
        try (Stream<Path> files = Files.list(backups())) {
            return files.map(p -> p.getFileName().toString()).toList();
        }
    }
}
