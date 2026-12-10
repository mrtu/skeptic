package dev.joao.skeptic.workflows.carry;

import static dev.joao.skeptic.workflows.carry.CarryHarness.HEAD;
import static dev.joao.skeptic.workflows.carry.CarryHarness.MERGE_BASE;
import static dev.joao.skeptic.workflows.carry.CarryHarness.PR;
import static dev.joao.skeptic.workflows.carry.CarryHarness.REBASED;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.export.ExportBackups;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The carry forward findings of the wave UXa review (UX1-1 to UX1-7, UXC-1), each pinned by a test. */
final class CarryForwardFixesTest {
    private static final CommitSha OTHER = CommitSha.of("ce96b7f03c29b216d773e6622df1b399e736d7c8");

    @TempDir
    Path temp;

    private CarryHarness harness;

    @BeforeEach
    void setUp() throws IOException {
        harness = new CarryHarness(temp);
    }

    @AfterEach
    void tearDown() {
        harness.close();
    }

    @Test
    void theVerdictForTheReviewedHeadIsFoundBehindANewerOneAgainstAnotherHead() {
        // UXC-1: REBASE_ONLY for (reviewed -> rebased), then a sync with another old head records (other -> rebased)
        harness.clock.advance(Duration.ofMinutes(5));
        harness.verdicts.record(
                new RebaseRecord(PR, OTHER, REBASED, RebaseResult.SUBSTANTIVE, harness.clock.instant()));

        CarryOutcome outcome = harness.carry();

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(outcome.code()).isEqualTo("CARRIED_FORWARD");
    }

    @Test
    void aReviewWithNoFindingIdIsCarriedAndRecognisedAsCarried() {
        // UX1-1: a clean Approve that raised nothing
        String text = harness.fileText();
        String noFindings = text.substring(0, text.indexOf("## Findings"))
                + "## Findings\nNo findings.\n\n"
                + text.substring(text.indexOf("## Not verified"))
                        .replace("""
                                Reviewed build script addition. Raised 101-W1 for missing error handling.

                                | ID | Disposition | Rationale |
                                |---|---|---|
                                | 101-W1 | Open | Raised: `scripts/build.sh:3` missing `set -e` |
                                """, "Reviewed build script addition. Nothing to raise.\n");
        write(harness.target(), noFindings);
        assertThat(DocumentedRulesLint.check(noFindings, PR)).isEmpty();

        CarryOutcome outcome = harness.carry();

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(outcome.code()).isEqualTo("CARRIED_FORWARD");
        assertThat(outcome.reason()).contains("0 log row(s) kept");
        String carried = harness.fileText();
        assertThat(carried)
                .contains("| Reviewed at head | `" + REBASED.hex() + "` |")
                .contains("### 2026-12-07 - human pass @ `4f8b569e6a` (skill 2026-09-09) - Approve\n\nCarried forward"
                        + " with no AI")
                .doesNotContain("| ID | Disposition | Rationale |");
        assertThat(DocumentedRulesLint.check(carried, PR)).isEmpty();

        // The carried file is recognised as carried: a second job writes nothing
        CarryOutcome again = harness.carry();
        assertThat(again.status()).as(again.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(again.code()).isEqualTo("ALREADY_CARRIED");
        assertThat(harness.fileText()).isEqualTo(carried);
    }

    @Test
    void aStatusQualifierWrittenWithoutParenthesesIsKept() {
        // UX1-2
        for (String status :
                List.of("Open - partially addressed, see the thread", "Open; narrowed to the script", "Open – kept")) {
            try (CarryHarness h = new CarryHarness(temp.resolve(String.valueOf(status.hashCode())))) {
                String before = h.fileText().replace("**Status:** Open", "**Status:** " + status);
                write(h.target(), before);

                CarryOutcome outcome = h.carry();

                assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
                String after = h.fileText();
                assertThat(after).contains("- **Raised:** 2026-01-10 · **Status:** " + status + "\n");
                // The finding block is byte for byte as it was
                String block = before.substring(before.indexOf("##### 101-W1"), before.indexOf("## Not verified"));
                assertThat(after).contains(block);
                assertThat(after).contains("| 101-W1 | Open | Carried forward: rebase only");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    @Test
    void aCarryThatExportedFirstKeepsTheBackupOfTheFileAsItWas() {
        // UX1-3: the export's backup holds the file before the export, the carry's the file before the carry
        String original = harness.fileText();
        recorded(harness.edits.changeSeverity(harness.key("101-W1"), Severity.BLOCKER, "joao"));
        JobId job = harness.carryJob();

        CarryOutcome outcome = harness.handler().carry(job, "{}", new CarryContext());

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(ExportBackups.of(harness.target(), job)).hasContent(original);
        Path carryBackup = ExportBackups.of(harness.target(), job, ExportBackups.CARRY);
        assertThat(carryBackup).exists();
        assertThat(content(carryBackup))
                .contains("- **Severity:** Blocker")
                .contains("| Reviewed at head | `" + HEAD.hex() + "` |");
    }

    @Test
    void aConflictAfterTheExportNeverRemovesTheExportsBackup() {
        // UX1-3: on CONFLICT only the carry's own backup goes
        String original = harness.fileText();
        recorded(harness.edits.changeSeverity(harness.key("101-W1"), Severity.BLOCKER, "joao"));
        DocumentedRulesLint rules = harness.rules;
        AtomicInteger staged = new AtomicInteger();
        harness.lint = (file, pr, version, previous) -> {
            // The export's staged file is the first linted against a previous one, the carry's the second
            if (previous.isPresent() && staged.getAndIncrement() == 1) {
                write(harness.target(), harness.fileText() + "\nA line the user wrote meanwhile.\n");
            }
            return rules.lint(file, pr, version, previous);
        };
        JobId job = harness.carryJob();

        CarryOutcome outcome = harness.handler().carry(job, "{}", new CarryContext());

        assertThat(outcome.code()).as(outcome.describe()).isEqualTo("CONFLICT");
        assertThat(ExportBackups.of(harness.target(), job)).hasContent(original);
        assertThat(ExportBackups.of(harness.target(), job, ExportBackups.CARRY)).doesNotExist();
    }

    @Test
    void whatTheExportFirstDidIsReportedWheneverItRan() {
        // UX1-4: an export that wrote, then a carry that fails its lint, says the export wrote
        recorded(harness.edits.changeSeverity(harness.key("101-W1"), Severity.BLOCKER, "joao"));
        DocumentedRulesLint rules = harness.rules;
        AtomicInteger staged = new AtomicInteger();
        harness.lint = (file, pr, version, previous) -> previous.isPresent() && staged.getAndIncrement() == 1
                ? LintResult.failed(List.of(LintViolation.of("R099", "a rule the carry broke")), "R099")
                : rules.lint(file, pr, version, previous);
        JobId job = harness.carryJob();

        CarryOutcome outcome = harness.handler().carry(job, "{}", new CarryContext());

        assertThat(outcome.code()).isEqualTo("LINT_FAILED");
        assertThat(outcome.reason()).contains("| export first: succeeded: EXPORTED: 1 edit(s) written");
        assertThat(harness.events.types(job))
                .containsExactly(
                        "carry-started", "export-started", "review-log-entry", "export-outcome", "carry-outcome");
        assertThat(event(job, "export-outcome")).startsWith("succeeded: EXPORTED: 1 edit(s) written");
    }

    @Test
    void noExportRanSoNoneIsReported() {
        JobId job = harness.carryJob();

        CarryOutcome outcome = harness.handler().carry(job, "{}", new CarryContext());

        // No pending edit: the exporter did not run, so nothing is said about it
        assertThat(outcome.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(outcome.reason()).doesNotContain("export first");
        assertThat(harness.events.types(job)).doesNotContain("export-outcome");
    }

    @Test
    void aFileWhoseReviewedHeadChangedBeforeTheReReadIsNotCarried() {
        // UX1-5: the reviewed-head check on the file read again after the export
        String moved = harness.fileText()
                .replace("| Reviewed at head | `" + HEAD.hex() + "` |", "| Reviewed at head | `" + OTHER.hex() + "` |");
        harness.probe = () -> {
            write(harness.target(), moved);
            return LinterProbe.accepting().humanPass();
        };

        CarryOutcome outcome = harness.carry();

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.code()).isEqualTo("REVIEW_FILE_CHANGED");
        assertThat(outcome.reason()).contains("no longer says it was reviewed at " + HEAD.hex());
        assertThat(harness.fileText()).isEqualTo(moved);
    }

    @Test
    void aCarryForwardHoldsThePrWriterLock() {
        // UX1-5: the queue serialises it with reviews and exports of the PR
        assertThat(JobType.CARRY_FORWARD.writesReviewFile()).isTrue();
    }

    @Test
    void aSecondJobOnAnAlreadyCarriedReviewHasACodeOfItsOwn() {
        // UX1-6: the history does not show two carries for one entry
        assertThat(harness.carry().code()).isEqualTo("CARRIED_FORWARD");
        String carried = harness.fileText();
        JobId second = harness.carryJob();

        CarryOutcome again = harness.handler().carry(second, "{}", new CarryContext());

        assertThat(again.status()).as(again.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(again.code()).isEqualTo("ALREADY_CARRIED");
        assertThat(again.reason()).contains("already carried forward to 4f8b569");
        assertThat(harness.fileText()).isEqualTo(carried);
        assertThat(ExportBackups.of(harness.target(), second, ExportBackups.CARRY))
                .doesNotExist();
    }

    @Test
    void aVerdictCheckedAgainstAnotherBaseThanTheFilesIsRefused() {
        // UX1-7: the verdict keeps the base rebase_check.sh compared from, and it must be the file's Base SHA
        harness.clock.advance(Duration.ofMinutes(5));
        harness.verdicts.record(new RebaseRecord(
                PR, HEAD, REBASED, RebaseResult.REBASE_ONLY, harness.clock.instant(), Optional.of(OTHER)));
        String before = harness.fileText();

        CarryOutcome outcome = harness.carry();

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).isEqualTo("NO_VERDICT");
        assertThat(outcome.reason()).contains("against base ce96b7f", "Base SHA is b04ea6a");
        assertThat(harness.fileText()).isEqualTo(before);

        // The file's own base is accepted
        harness.clock.advance(Duration.ofMinutes(5));
        harness.verdicts.record(new RebaseRecord(
                PR, HEAD, REBASED, RebaseResult.REBASE_ONLY, harness.clock.instant(), Optional.of(MERGE_BASE)));
        assertThat(harness.carry().code()).isEqualTo("CARRIED_FORWARD");
    }

    private String event(JobId job, String type) {
        return harness.events.events().stream()
                .filter(e -> e.job().equals(job) && e.type().equals(type))
                .map(JobEvent::summary)
                .findFirst()
                .orElseThrow();
    }

    private static void recorded(EditOutcome outcome) {
        if (!(outcome instanceof EditOutcome.Recorded)) {
            throw new AssertionError("refused: " + outcome);
        }
    }

    private static String content(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write(Path file, String text) {
        try {
            Files.writeString(file, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
