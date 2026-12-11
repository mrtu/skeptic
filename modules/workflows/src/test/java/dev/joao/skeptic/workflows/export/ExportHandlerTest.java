package dev.joao.skeptic.workflows.export;

import static dev.joao.skeptic.workflows.export.ExportHarness.PR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@code export} job on the fixture repository's PR 101: each {@code ExportResult} and each check before it ends
 * the job as DESIGN §5.2 and the brief say, and only {@code EXPORTED} changes the file or the edits.
 */
class ExportHandlerTest {
    @TempDir
    Path temp;

    private ExportHarness h;
    private final StubContext context = new StubContext();

    @BeforeEach
    void setUp() throws IOException {
        h = new ExportHarness(temp);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private List<String> events(JobId job) {
        return h.events.events().stream()
                .filter(e -> e.job().equals(job))
                .map(e -> e.type() + " " + e.summary())
                .toList();
    }

    @Test
    void anAttemptLeftStagedIsCompletedByTheNextExportJobWithNothingPending() throws Exception {
        // Wave M3b review, N19-3: the job answered NOTHING_PENDING before the exporter could recover the attempt, so
        // the store kept Warning while the file said Blocker
        JobId crashed = h.attemptLeftStagedWithNothingPending();
        JobId job = h.exportJob();

        h.handler().handle(job, "{}", context);

        assertThat(h.attempt(crashed)).isEqualTo("DONE");
        assertThat(h.severityOfW1InTheStore()).isEqualTo("BLOCKER");
        assertThat(h.edits.pending(PR)).isEmpty();
    }

    @Test
    void anExportWritesTheEditsAsAHumanPassThatLintsCleanAndMarksThemExportedByTheJob() throws Exception {
        PendingEdit severity = h.severityOfW1();
        PendingEdit added = h.addSuggestion();
        JobId job = h.exportJob();

        h.handler().handle(job, "{}", context);

        String text = h.fileText();
        assertThat(text)
                .contains("##### 101-W1 - Shell script lacks error handling")
                .contains("- **Severity:** Blocker (changed from Warning on 2026-12-07)")
                .contains("##### 101-S1 - Build output is not checked")
                .contains("- **Where:** `scripts/build.sh:3`")
                .contains("### 2026-12-07 - human pass @ `96c6d84847` (skill 2026-09-09) - Approve")
                .contains("| 101-W1 | Open | Severity changed from Warning to Blocker: Changed by the reviewer |");
        assertThat(text.indexOf("- human pass @")).isLessThan(text.indexOf("- initial review @"));
        // Clean against the documented rules, with the file before the export as --previous
        assertThat(DocumentedRulesLint.check(text, PR)).isEmpty();
        assertThat(h.state(severity)).isEqualTo("EXPORTED " + job.value());
        assertThat(h.state(added)).isEqualTo("EXPORTED " + job.value());
        assertThat(h.edits.pending(PR)).isEmpty();
        assertThat(context.stages()).containsOnlyKeys(ExportHandler.STAGE);
        assertThat(events(job))
                .hasSize(3)
                .first()
                .asString()
                .startsWith("export-started 2 pending edit(s) of PR 101 into " + h.target());
        assertThat(events(job).get(1)).startsWith("review-log-entry ");
        assertThat(events(job).get(2))
                .startsWith("export-outcome succeeded: EXPORTED: 2 edit(s) written into " + h.target())
                .endsWith("new ids 101-S1");
    }

    @Test
    void anExportRecordsTheHeadingAndPlaceOfTheEntryItWrote() throws Exception {
        // FIX-27: the history pairs the job with exactly this entry (UX3-4), never a guess by kind and day
        h.severityOfW1();
        JobId job = h.exportJob();

        h.handler().handle(job, "{}", context);

        List<JobEvent> written = h.events.events().stream()
                .filter(e -> e.job().equals(job) && e.type().equals("review-log-entry"))
                .toList();
        assertThat(written).singleElement().satisfies(e -> {
            assertThat(e.detail())
                    .as("JobEvent.detail is a trace step in the contract")
                    .isEmpty();
            assertThat(e.summary()).isEqualTo("2026-12-07 human pass @ 96c6d84847, entry 2 of the log");
        });
    }

    @Test
    void anExportThatWritesNothingRecordsNoEntry() throws Exception {
        JobId job = h.exportJob();

        h.handler().handle(job, "{}", context);

        assertThat(events(job)).noneMatch(e -> e.startsWith("review-log-entry"));
    }

    @Test
    void theFileBeforeTheExportIsThePreviousTheLintChecksIdHistoryAgainst() throws Exception {
        byte[] before = Files.readAllBytes(h.target());
        List<Optional<byte[]>> previous = new java.util.ArrayList<>();
        h.lint = (file, pr, version, prev) -> {
            previous.add(prev.map(ExportHandlerTest::bytes));
            return h.rules.lint(file, pr, version, prev);
        };
        h.severityOfW1();

        h.handler().handle(h.exportJob(), "", context);

        // The lint as it is (no previous), then the export against the file as read
        assertThat(previous).hasSize(2);
        assertThat(previous.get(0)).isEmpty();
        assertThat(previous.get(1)).hasValueSatisfying(p -> assertThat(p).isEqualTo(before));
    }

    @Test
    void nothingPendingSucceedsWithoutReadingOrLintingTheFile() throws Exception {
        JobId job = h.exportJob();
        byte[] before = Files.readAllBytes(h.target());

        ExportOutcome outcome = h.handler().export(job, "{}", context);

        assertThat(outcome).isEqualTo(ExportOutcome.succeeded("NOTHING_PENDING", "PR 101 has no pending edit"));
        assertThat(h.rules.seen).isEmpty();
        assertThat(h.target()).hasBinaryContent(before);
        assertThat(events(job))
                .containsExactly("export-outcome succeeded: NOTHING_PENDING: PR 101 has no pending edit");
    }

    @Test
    void editsOfDraftsNobodyAcceptedAreNothingToWriteAndSaySoInTheOutcome() throws Exception {
        PendingEdit added = h.addSuggestion();
        // An agent's draft with a pending severity change: it waits for an accept
        String draft = h.ids.next();
        dev.joao.skeptic.findings.testing.History.seed(
                h.db.dataSource(), jdbc -> jdbc.sql("""
                        INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, introduced,
                            origin, status)
                        VALUES (?, 101, '101-W7', 'W', 'WARNING', 'Agent draft', 'INTRODUCED', 'SUBMISSION', 'DRAFT')
                        """).param(draft).update());
        ExportHarness.recorded(h.edits.changeSeverity(
                dev.joao.skeptic.core.model.FindingKey.of(draft), dev.joao.skeptic.core.model.Severity.NIT, "joao"));
        ExportHarness.recorded(h.edits.undo(added.id(), "joao"));
        byte[] before = Files.readAllBytes(h.target());

        ExportOutcome outcome = h.handler().export(h.exportJob(), "{}", context);

        assertThat(outcome.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(outcome.reasonText())
                .isEqualTo("NOTHING_PENDING: nothing to write, 1 edit(s) of drafts wait for an accept");
        assertThat(h.target()).hasBinaryContent(before);
    }

    @Test
    void aReviewFileThatFailsTheLintIsReadOnlyAndTheJobNeedsAttention() throws Exception {
        PendingEdit edit = h.severityOfW1();
        h.lint = (file, pr, version, prev) ->
                LintResult.failed(List.of(LintViolation.of("R030", 12, "no Not verified section")), "R030");
        byte[] before = Files.readAllBytes(h.target());
        JobId job = h.exportJob();

        assertThatThrownBy(() -> h.handler().handle(job, "{}", context))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
                    assertThat(e.outcome().reason())
                            .startsWith("READ_ONLY: " + h.target() + " fails the linter as it is")
                            .endsWith(": R030 line 12: no Not verified section");
                });
        assertThat(h.target()).hasBinaryContent(before);
        assertThat(h.state(edit)).isEqualTo("PENDING -");
        assertThat(context.stages()).isEmpty();
    }

    @Test
    void anExportThatFailsTheLintWritesNothingAndTheJobNeedsAttention() throws Exception {
        PendingEdit edit = h.severityOfW1();
        // The file as it is passes, the exported one does not
        h.lint = (file, pr, version, prev) -> prev.isEmpty()
                ? LintResult.passed("ok")
                : LintResult.failed(List.of(LintViolation.of("R022", "no row for 101-W1")), "R022 raw");
        byte[] before = Files.readAllBytes(h.target());
        JobId job = h.exportJob();

        assertThatThrownBy(() -> h.handler().handle(job, "{}", context))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
                    assertThat(e.outcome().reason())
                            .isEqualTo("LINT_FAILED: the exported file failed the linter, nothing was written and the"
                                    + " edits stay pending: R022: no row for 101-W1");
                });
        assertThat(h.target()).hasBinaryContent(before);
        assertThat(h.state(edit)).isEqualTo("PENDING -");
    }

    @Test
    void aFileChangedOnDiskDuringTheExportIsAConflictWithTheDiffInAnEvent() throws Exception {
        PendingEdit edit = h.severityOfW1();
        String outside = h.fileText() + "\nEdited by hand while the export ran.\n";
        h.lint = (file, pr, version, prev) -> {
            if (prev.isPresent()) {
                write(h.target(), outside);
            }
            return h.rules.lint(file, pr, version, prev);
        };
        JobId job = h.exportJob();

        ExportOutcome outcome = h.handler().export(job, "{}", context);

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.code()).isEqualTo("CONFLICT");
        assertThat(h.fileText()).isEqualTo(outside);
        assertThat(h.state(edit)).isEqualTo("PENDING -");
        List<JobEvent> conflict = h.events.events().stream()
                .filter(e -> e.job().equals(job) && e.type().equals("export-conflict"))
                .toList();
        assertThat(conflict)
                .singleElement()
                .satisfies(e -> assertThat(e.summary())
                        .contains("Edited by hand while the export ran.")
                        .contains("human pass"));
    }

    @Test
    void aFileTheExporterRefusesFailsTheJob() throws Exception {
        PendingEdit edit = h.severityOfW1();
        // Someone pasted another PR's review into the file. An edit of a finding the file no longer has lapses
        // instead (wave M2b review, W-2, ExportGateTest)
        write(h.target(), h.fileText().replace("| PR | [#101]", "| PR | [#102]"));

        assertThatThrownBy(() -> h.handler().handle(h.exportJob(), "{}", context))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.FAILED);
                    assertThat(e.outcome().reason()).startsWith("REFUSED: ").contains("PR 102");
                });
        assertThat(h.state(edit)).isEqualTo("PENDING -");
    }

    @Test
    void aLinterThatCannotRunIsARefusal() throws Exception {
        h.severityOfW1();
        h.lint = (file, pr, version, prev) -> LintResult.linterError("python3: not found");

        ExportOutcome outcome = h.handler().export(h.exportJob(), "{}", context);

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).isEqualTo("REFUSED");
    }

    @Test
    void pendingEditsWithNoReviewFileFailTheJob() throws Exception {
        h.addSuggestion();
        Files.delete(h.target());

        ExportOutcome outcome = h.handler().export(h.exportJob(), "{}", context);

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.reasonText())
                .isEqualTo("NO_REVIEW_FILE: PR 101 has 1 pending edit(s) and no review file in " + h.reviewsDir
                        + ". Run a review first: its plan carries the edits");
        assertThat(h.rules.seen).isEmpty();
    }

    @Test
    void twoReviewFilesForThePrNeedAttention() throws Exception {
        h.severityOfW1();
        Files.copy(h.target(), h.reviewsDir.resolve("OTHER-1_pr_101_review.md"));
        byte[] before = Files.readAllBytes(h.target());

        ExportOutcome outcome = h.handler().export(h.exportJob(), "{}", context);

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.code()).isEqualTo("AMBIGUOUS_REVIEW_FILE");
        assertThat(h.target()).hasBinaryContent(before);
        assertThat(h.rules.seen).isEmpty();
    }

    @Test
    void jobRowsWithoutAPrOrWithParamsOrUnknownFailBeforeAnythingIsRead() throws Exception {
        h.severityOfW1();
        ExportHandler handler = h.handler();

        assertThat(handler.export(h.job(JobType.EXPORT, OptionalInt.empty(), "{}"), "{}", context)
                        .reasonText())
                .isEqualTo("NO_PR: an export job needs a PR number");
        assertThat(handler.export(JobId.of(h.ids.next()), "{}", context).code()).isEqualTo("JOB_NOT_FOUND");
        assertThat(handler.export(h.exportJob(), "{\"effort\":\"high\"}", context)
                        .reasonText())
                .isEqualTo("INVALID_PARAMS: an export takes no params, got {\"effort\":\"high\"}");
        assertThat(handler.export(h.exportJob(), "not json", context).reasonText())
                .isEqualTo("INVALID_PARAMS: params are not JSON: not json");
        assertThat(handler.export(h.exportJob(), "[]", context).code()).isEqualTo("INVALID_PARAMS");
        assertThat(h.rules.seen).isEmpty();
        assertThat(h.edits.pending(PR)).hasSize(1);
    }

    @Test
    void aCancelledJobExportsNothingAndReturns() throws Exception {
        PendingEdit edit = h.severityOfW1();
        context.cancel();
        JobId job = h.exportJob();

        h.handler().handle(job, "{}", context);

        assertThat(h.handler().export(job, "{}", context).status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(h.state(edit)).isEqualTo("PENDING -");
        assertThat(h.rules.seen).isEmpty();
    }

    @Test
    void aJobWhoseStageCompletedBeforeARestartIsNotExportedAgain() throws Exception {
        h.severityOfW1();
        AtomicInteger lints = new AtomicInteger();
        h.lint = (file, pr, version, prev) -> {
            lints.incrementAndGet();
            return h.rules.lint(file, pr, version, prev);
        };
        JobId job = h.exportJob();
        h.handler().handle(job, "{}", context);
        int afterFirst = lints.get();
        ExportHarness.recorded(
                h.edits.changeSeverity(h.key("101-W1"), dev.joao.skeptic.core.model.Severity.SUGGESTION, "joao"));

        // The queue runs it again after a restart, with the stage it recorded
        ExportOutcome again = h.handler().export(job, "{}", context);

        assertThat(again.code()).isEqualTo("ALREADY_DONE");
        assertThat(again.reason()).startsWith("EXPORTED: 1 edit(s) written");
        assertThat(lints.get()).isEqualTo(afterFirst);
        assertThat(h.edits.pending(PR)).hasSize(1);
    }

    @Test
    void theHandlerIsDeterministicWithOneStage() {
        ExportHandler handler = h.handler();

        assertThat(handler.isDeterministic()).isTrue();
        assertThat(handler.stages()).containsExactly("export");
    }

    @Test
    void reasonsAreCutAndDescribedForTheEventStream() {
        ExportOutcome outcome = ExportOutcome.needsAttention("LINT_FAILED", "x".repeat(5000));

        assertThat(outcome.reason())
                .hasSize(ExportOutcome.REASON_LIMIT + " [2952 more characters cut]".length())
                .endsWith(" [2952 more characters cut]");
        assertThat(outcome.describe()).startsWith("needs-attention: LINT_FAILED: xxx");
        assertThatThrownBy(() -> ExportOutcome.failed(" ", "r")).isInstanceOf(IllegalArgumentException.class);
        assertThat(ExportSettings.humanPass(h.reviewsDir).kind()).isEqualTo(LogEntryKind.HUMAN_PASS);
        assertThatThrownBy(() -> new ExportSettings(h.reviewsDir, LogEntryKind.INITIAL_REVIEW))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static byte[] bytes(Path p) {
        try {
            return Files.readAllBytes(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write(Path p, String text) {
        try {
            Files.writeString(p, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
