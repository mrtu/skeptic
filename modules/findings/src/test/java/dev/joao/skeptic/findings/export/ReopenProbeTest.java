package dev.joao.skeptic.findings.export;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The reopen probe (finding-threads §3.3): a closed id written back by the export's own reopen, linted against a file
 * where a re-review fixed it, decides whether a reopen keeps its id.
 */
class ReopenProbeTest {
    @TempDir
    Path skill;

    @BeforeEach
    void scripts() throws IOException {
        Files.createDirectories(skill.resolve("scripts"));
        Files.writeString(skill.resolve("scripts/review_lint.py"), "v1");
    }

    private ReopenProbe probe(ExportLint lint) {
        return FindingsModule.reopenProbe(
                lint,
                skill,
                java.time.Clock.fixed(java.time.Instant.parse("2026-12-11T00:00:00Z"), java.time.ZoneOffset.UTC),
                Runnable::run);
    }

    @Test
    void aLinterThatTakesAClosedIdBackAcceptsAndSeesTheReopenAsTheExportWritesIt() {
        DocumentedRulesLint lint = new DocumentedRulesLint();

        LinterProbe.HumanPass answer = probe(lint).sameId(Duration.ofSeconds(5));

        assertThat(answer.support()).as(answer.detail()).isEqualTo(LinterProbe.Support.ACCEPTED);
        assertThat(lint.seen).hasSize(2);
        assertThat(lint.seen.get(0)).contains("| 100-W2 | Fixed |").doesNotContain("##### 100-W2");
        assertThat(lint.seen.get(1))
                .contains(
                        "##### 100-W2 - Second probe finding",
                        "| 100-W2 | Open | Reopened by the reviewer: the probe reopens it |",
                        "human pass @")
                .doesNotContain("100-W3");
    }

    @Test
    void aLinterThatRefusesAClosedIdBackRejectsWithItsErrors() {
        ExportLint noReturn = new ExportLint() {
            @Override
            public LintResult lint(Path file, PrNumber pr, LocalDate skillVersion, Optional<Path> previous) {
                if (previous.isPresent() && read(file).contains("##### 100-W2")) {
                    return LintResult.failed(
                            List.of(LintViolation.of("R043", 1, "100-W2 was closed and is back in Findings")), "R043");
                }
                return new DocumentedRulesLint().lint(file, pr, skillVersion, previous);
            }
        };

        LinterProbe.HumanPass answer = probe(noReturn).sameId(Duration.ofSeconds(5));

        assertThat(answer.support()).isEqualTo(LinterProbe.Support.REJECTED);
        assertThat(answer.detail())
                .contains("a closed finding id coming back", "R043: 100-W2 was closed and is back in Findings");
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
