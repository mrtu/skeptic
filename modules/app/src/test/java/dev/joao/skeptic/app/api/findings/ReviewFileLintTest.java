package dev.joao.skeptic.app.api.findings;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.export.ExportRequest;
import dev.joao.skeptic.findings.export.ExportResult;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The workspace's read-only flag is the exporter's own refusal, kept per content. */
class ReviewFileLintTest {

    private static final PrNumber PR = PrNumber.of(7701);
    private static final Path FILE = Path.of("/reviews/NO-ISSUE_pr_7701_review.md");

    /** Answers with the next scripted refusal and counts the calls. */
    private static final class Scripted implements Exporter {
        final List<Optional<ExportResult>> answers = new ArrayList<>();
        int calls;

        @Override
        public ExportResult export(ExportRequest request) {
            throw new AssertionError("no export here");
        }

        @Override
        public Optional<ExportResult> refusal(PrNumber pr, Path reviewFile) {
            calls++;
            return answers.isEmpty() ? Optional.empty() : answers.removeFirst();
        }
    }

    @Test
    void mapsEachRefusal() {
        assertThat(ReviewFileLint.of(Optional.empty()).status()).isEqualTo(ReviewFileLint.Status.PASSED);

        ReviewFileLint.Result failed = ReviewFileLint.of(Optional.of(new ExportResult.ReadOnly(
                List.of(LintViolation.of("R022", 3, "<b>no row</b>"), LintViolation.of("R030", "no line")))));
        assertThat(failed.status()).isEqualTo(ReviewFileLint.Status.FAILED);
        assertThat(failed.errors()).containsExactly("R022 line 3: <b>no row</b>", "R030: no line");

        ReviewFileLint.Result refused =
                ReviewFileLint.of(Optional.of(new ExportResult.Refused(List.of("the linter could not run"))));
        assertThat(refused.status()).isEqualTo(ReviewFileLint.Status.UNAVAILABLE);
        assertThat(refused.errors()).containsExactly("the linter could not run");
    }

    @Test
    void aVerdictIsKeptPerPrAndContentButAnUnavailableOneIsAskedAgain() {
        Scripted exporter = new Scripted();
        ReviewFileLint lint = new ReviewFileLint(exporter);
        byte[] one = "one".getBytes(StandardCharsets.UTF_8);

        assertThat(lint.lint(PR, FILE, one).status()).isEqualTo(ReviewFileLint.Status.PASSED);
        assertThat(lint.lint(PR, FILE, one).status()).isEqualTo(ReviewFileLint.Status.PASSED);
        assertThat(exporter.calls).isEqualTo(1);

        lint.lint(PrNumber.of(7702), FILE, one);
        assertThat(exporter.calls).as("another PR").isEqualTo(2);

        byte[] two = "two".getBytes(StandardCharsets.UTF_8);
        exporter.answers.add(Optional.of(new ExportResult.Refused(List.of("no python"))));
        exporter.answers.add(Optional.of(new ExportResult.ReadOnly(List.of(LintViolation.of("R1", "bad")))));
        assertThat(lint.lint(PR, FILE, two).status()).isEqualTo(ReviewFileLint.Status.UNAVAILABLE);
        assertThat(lint.lint(PR, FILE, two).status()).isEqualTo(ReviewFileLint.Status.FAILED);
        assertThat(lint.lint(PR, FILE, two).status()).isEqualTo(ReviewFileLint.Status.FAILED);
        assertThat(exporter.calls).isEqualTo(4);
    }
}
