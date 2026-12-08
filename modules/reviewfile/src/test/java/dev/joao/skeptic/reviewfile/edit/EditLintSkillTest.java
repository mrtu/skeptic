package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Every operation's output, in the pass that completes it, lints clean with the real {@code review_lint.py},
 * warnings included. The lint gets the unedited fixture as {@code --previous}, so the id-history rules
 * (R040 to R043) run too. Tagged {@code skill}: a missing skill fails rather than skips.
 */
@Tag("skill")
class EditLintSkillTest {

    private static final Pattern FIXTURE_PR = Pattern.compile("_pr_(\\d+)_");

    @TempDir
    Path dir;

    @Test
    void reReviewWithEveryFindingOpen() throws IOException {
        assertLintsClean(PR_201, Passes.allOpen(load(PR_201), LogEntryKind.RE_REVIEW));
    }

    @Test
    void initialReviewOnADraftWithoutALog() throws IOException {
        assertLintsClean(PR_202, Passes.initialReview(load(PR_202)));
    }

    @Test
    void removedFindingsWithTheirClosingDispositions() throws IOException {
        assertLintsClean(PR_201, Passes.closeTwo(load(PR_201), LogEntryKind.RE_REVIEW));
    }

    @Test
    void insertedFindingsWithNewIdsAndANewSection() throws IOException {
        assertLintsClean(PR_201, Passes.insertTwo(load(PR_201), LogEntryKind.RE_REVIEW));
    }

    @Test
    void insertedFindingInTheCompactLayout() throws IOException {
        ReviewFile file = load(PR_203);
        ReviewFile edited = ReviewFileEditor.insertFinding(file, Passes.retryFinding(Severity.BLOCKER))
                .orElseThrow()
                .file();
        edited = ReviewFileEditor.appendLogEntry(edited, entry(LogEntryKind.RE_REVIEW, rows(edited)))
                .orElseThrow();
        assertLintsClean(PR_203, edited);
    }

    @Test
    void severityChangeKeepsTheIdAndSection() throws IOException {
        assertLintsClean(PR_201, Passes.promote(load(PR_201), LogEntryKind.RE_REVIEW));
    }

    @Test
    void regressedStatus() throws IOException {
        assertLintsClean(PR_201, Passes.regress(load(PR_201), LogEntryKind.RE_REVIEW));
    }

    @Test
    void statusLineOnItsOwn() throws IOException {
        ReviewFile file = load(PR_201);
        assertLintsClean(
                PR_201,
                ReviewFileEditor.setStatus(file, id("201-W2"), Disposition.REGRESSED)
                        .orElseThrow());
    }

    @Test
    void metadataRowsOnTheirOwn() throws IOException {
        assertLintsClean(PR_201, Passes.newHead(load(PR_201)));
    }

    @Test
    void wholeExportAsAReReview() throws IOException {
        assertLintsClean(PR_201, Passes.export(load(PR_201), LogEntryKind.RE_REVIEW));
    }

    @Test
    @Disabled("SKL-2: review_lint.py accepts only 'initial review' and 're-review' until skill edit 2 (DESIGN §7.9)"
            + " adds 'human pass'. The unit tests check the kind against the documented rules meanwhile")
    void wholeExportAsAHumanPass() throws IOException {
        assertLintsClean(PR_201, Passes.export(load(PR_201), LogEntryKind.HUMAN_PASS));
    }

    private void assertLintsClean(String fixture, ReviewFile edited) throws IOException {
        Path skill = Optional.ofNullable(System.getenv("SKEPTIC_SKILL_DIR"))
                .map(Path::of)
                .orElse(Path.of(System.getProperty("user.home"), ".claude-optz/skills/code-review"));
        assertThat(skill.resolve("scripts/review_lint.py")).isRegularFile();

        Path out = dir.resolve(fixture);
        Files.writeString(out, text(edited));
        Matcher name = FIXTURE_PR.matcher(fixture);
        assertThat(name.find()).isTrue();
        PrNumber pr = PrNumber.of(Integer.parseInt(name.group(1)));

        LintResult result =
                new ReviewLint(skill, ProcessRunners.jdk()).lint(out, pr, SKILL, Optional.of(DIR.resolve(fixture)));

        assertThat(result.violations()).as(result.rawOutput()).isEmpty();
        assertThat(result.outcome()).isEqualTo(LintResult.Outcome.PASSED);
    }
}
