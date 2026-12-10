package dev.joao.skeptic.workflows.carry;

import static dev.joao.skeptic.workflows.carry.CarryHarness.PR;
import static dev.joao.skeptic.workflows.carry.CarryHarness.REBASED;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The carry forward judged by the user's real {@code review_lint.py} (wave UXa review, UX1-5): until now only the
 * test double {@link DocumentedRulesLint} had judged a carried file. Tagged {@code skill}: a missing skill fails
 * rather than skips.
 */
@Tag("skill")
class CarrySkillTest {
    private static final LocalDate SKILL_VERSION = LocalDate.of(2026, 9, 9);

    @TempDir
    Path temp;

    private static ReviewLint realLint(CarryHarness h) {
        Path skill = Optional.ofNullable(System.getenv("SKEPTIC_SKILL_DIR"))
                .map(Path::of)
                .orElse(Path.of(System.getProperty("user.home"), ".claude-optz/skills/code-review"));
        assertThat(skill.resolve("scripts/review_lint.py")).isRegularFile();
        return new ReviewLint(skill, h.processes);
    }

    @Test
    void aCarriedFileLintsCleanAgainstTheFileItReplaced() throws IOException {
        try (CarryHarness h = new CarryHarness(temp)) {
            ReviewLint lint = realLint(h);
            h.lint = lint::lint;
            Path before = Files.copy(h.target(), temp.resolve("before.md"));

            CarryOutcome outcome = h.carry();

            assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(h.fileText()).contains("| Reviewed at head | `" + REBASED.hex() + "` |");
            LintResult again = lint.lint(h.target(), PR, SKILL_VERSION, Optional.of(before));
            assertThat(again.violations()).as(again.rawOutput()).isEmpty();
        }
    }

    /**
     * Wave UXb review, F24-1: a head committed after midnight east of UTC, carried while UTC is still on the day
     * before, failed R004 of the real linter. The pass is dated the head's own day.
     */
    @Test
    void aHeadCommittedADayAheadOfUtcIsCarriedCleanByTheRealLinter() throws IOException {
        try (CarryHarness h = new CarryHarness(temp)) {
            ReviewLint lint = realLint(h);
            Path before = Files.copy(h.target(), temp.resolve("before.md"));
            dev.joao.skeptic.reviewfile.ReviewFile file = dev.joao.skeptic.reviewfile.ReviewFileParser.create()
                    .parse(Files.readAllBytes(before))
                    .file()
                    .orElseThrow();
            dev.joao.skeptic.workflows.internal.carry.CarriedFile.Target ahead =
                    new dev.joao.skeptic.workflows.internal.carry.CarriedFile.Target(
                            CarryHarness.HEAD,
                            REBASED,
                            CarryHarness.MERGE_BASE,
                            java.time.OffsetDateTime.parse("2026-12-08T01:00:00+09:00"));

            dev.joao.skeptic.workflows.internal.carry.CarriedFile.Built built =
                    dev.joao.skeptic.workflows.internal.carry.CarriedFile.carry(
                            file, ahead, LocalDate.parse("2026-12-07"));

            assertThat(built).isInstanceOf(dev.joao.skeptic.workflows.internal.carry.CarriedFile.Built.Carried.class);
            Path carried = Files.write(
                    temp.resolve("carried.md"),
                    dev.joao.skeptic.reviewfile.ReviewFileWriter.create()
                            .write(((dev.joao.skeptic.workflows.internal.carry.CarriedFile.Built.Carried) built)
                                    .file()));
            LintResult result = lint.lint(carried, PR, SKILL_VERSION, Optional.of(before));
            assertThat(result.violations()).as(result.rawOutput()).isEmpty();
        }
    }

    @Test
    void aCarryThatExportsFirstLintsCleanToo() throws IOException {
        try (CarryHarness h = new CarryHarness(temp)) {
            ReviewLint lint = realLint(h);
            h.lint = lint::lint;
            Path before = Files.copy(h.target(), temp.resolve("before.md"));
            assertThat(h.edits.changeSeverity(h.key("101-W1"), Severity.BLOCKER, "joao"))
                    .isInstanceOf(EditOutcome.Recorded.class);

            CarryOutcome outcome = h.carry();

            assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(outcome.reason()).contains("export first: succeeded: EXPORTED");
            LintResult again = lint.lint(h.target(), PR, SKILL_VERSION, Optional.of(before));
            assertThat(again.violations()).as(again.rawOutput()).isEmpty();
        }
    }

    @Test
    void aReviewThatRaisedNoIdIsCarriedAndLintsClean() throws IOException {
        // UX1-1 after the user's R022 change (2026-12-10): the real linter accepts a newest entry without a disposition
        // table when no id was ever raised, so a review with no finding id is carried forward, and the carried file,
        // whose new entry has no table either, lints clean against the file it replaced
        try (CarryHarness h = new CarryHarness(temp)) {
            ReviewLint lint = realLint(h);
            h.lint = lint::lint;
            String text = h.fileText();
            String noFindings = text.substring(0, text.indexOf("## Findings"))
                    + "## Findings\nNo findings.\n\n"
                    + text.substring(text.indexOf("## Not verified"))
                            .replace("""
                                    Reviewed build script addition. Raised 101-W1 for missing error handling.

                                    | ID | Disposition | Rationale |
                                    |---|---|---|
                                    | 101-W1 | Open | Raised: `scripts/build.sh:3` missing `set -e` |
                                    """, "Reviewed build script addition. Nothing to raise.\n");
            Files.writeString(h.target(), noFindings);
            LintResult first = lint.lint(h.target(), PR, SKILL_VERSION, Optional.empty());
            assertThat(first.violations()).as(first.rawOutput()).isEmpty();
            Path before = Files.copy(h.target(), temp.resolve("before.md"));

            CarryOutcome outcome = h.carry();

            assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(h.fileText())
                    .contains("| Reviewed at head | `" + REBASED.hex() + "` |")
                    .contains("the review raised no finding id to carry")
                    .doesNotContain("| ID | Disposition | Rationale |");
            LintResult again = lint.lint(h.target(), PR, SKILL_VERSION, Optional.of(before));
            assertThat(again.violations()).as(again.rawOutput()).isEmpty();
        }
    }
}
