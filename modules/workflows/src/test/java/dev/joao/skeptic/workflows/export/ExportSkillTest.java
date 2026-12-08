package dev.joao.skeptic.workflows.export;

import static dev.joao.skeptic.workflows.export.ExportHarness.PR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@code export} job on the fixture repository, linted by the user's real {@code review_lint.py}: the exporter
 * lints with it before promoting, and the promoted file lints clean again, warnings included, against the file it
 * replaced. Tagged {@code skill}: a missing skill fails rather than skips.
 *
 * <p>The real lint accepts {@code human pass} only after SKL-2, so the job exports as a {@code re-review} here and
 * the {@code human pass} case is disabled. {@link ExportHandlerTest} checks the kind against the documented rules.
 */
@Tag("skill")
class ExportSkillTest {
    @TempDir
    Path temp;

    @Test
    void anExportJobAsAReReviewLintsCleanWithTheRealLint() throws Exception {
        assertExportLintsClean(LogEntryKind.RE_REVIEW);
    }

    @Test
    @Disabled("SKL-2: review_lint.py accepts only 'initial review' and 're-review' until skill edit 2 (DESIGN §7.9)"
            + " adds 'human pass'. ExportHandlerTest checks the kind against the documented rules meanwhile")
    void anExportJobAsAHumanPassLintsCleanWithTheRealLint() throws Exception {
        assertExportLintsClean(LogEntryKind.HUMAN_PASS);
    }

    private void assertExportLintsClean(LogEntryKind kind) throws IOException {
        Path skill = Optional.ofNullable(System.getenv("SKEPTIC_SKILL_DIR"))
                .map(Path::of)
                .orElse(Path.of(System.getProperty("user.home"), ".claude-optz/skills/code-review"));
        assertThat(skill.resolve("scripts/review_lint.py")).isRegularFile();
        try (ExportHarness h = new ExportHarness(temp)) {
            ReviewLint lint = new ReviewLint(skill, h.processes);
            h.lint = lint::lint;
            Path before = Files.copy(h.target(), temp.resolve("before.md"));
            PendingEdit severity = h.severityOfW1();
            PendingEdit added = h.addSuggestion();
            JobId job = h.exportJob();
            ExportHandler handler = new ExportHandler(
                    new ExportSettings(h.reviewsDir, kind),
                    new ExportHandler.Ports(id -> Optional.ofNullable(h.jobs.get(id)), h.exporter, h.edits, h.events));

            ExportOutcome outcome = handler.export(job, "{}", new StubContext());

            assertThat(outcome.code()).as(outcome.reasonText()).isEqualTo("EXPORTED");
            LintResult again = lint.lint(h.target(), PR, LocalDate.of(2026, 9, 9), Optional.of(before));
            assertThat(again.violations()).as(again.rawOutput()).isEmpty();
            assertThat(h.fileText())
                    .contains("- " + kind.label() + " @ `96c6d84847`", "##### 101-S1 - Build output is not checked");
            assertThat(h.state(severity)).isEqualTo("EXPORTED " + job.value());
            assertThat(h.state(added)).isEqualTo("EXPORTED " + job.value());
        }
    }
}
