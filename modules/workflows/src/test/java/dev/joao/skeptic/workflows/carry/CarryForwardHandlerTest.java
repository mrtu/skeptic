package dev.joao.skeptic.workflows.carry;

import static dev.joao.skeptic.workflows.carry.CarryHarness.HEAD;
import static dev.joao.skeptic.workflows.carry.CarryHarness.PR;
import static dev.joao.skeptic.workflows.carry.CarryHarness.REBASED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.export.ExportBackups;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@code CARRY_FORWARD} job (UX §3.3) over the fixture repository's rebase-only head: what it writes, what it
 * refuses, and that it re-maps the anchors with no AI.
 */
final class CarryForwardHandlerTest {
    private static final String ROW = "| 101-W1 | Open | Carried forward: rebase only (rebase_check.sh found the same"
            + " changes, `96c6d84` → `4f8b569`) |";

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
    void carriesTheReviewToTheRebaseOnlyHeadWithAHumanPassAndNothingElseChanged() {
        String before = harness.fileText();
        JobId job = harness.carryJob();
        CarryContext context = new CarryContext();

        CarryOutcome outcome = harness.handler().carry(job, "{}", context);

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(outcome.code()).isEqualTo("CARRIED_FORWARD");
        String after = harness.fileText();
        int start = after.indexOf("### 2026-12-07 - human pass @ `4f8b569e6a` (skill 2026-09-09) - Approve");
        int end = after.indexOf("### 2026-01-10 - initial review");
        assertThat(start).as(after).isPositive();
        String entry = after.substring(start, end);
        assertThat(entry)
                .contains("Carried forward with no AI: rebase_check.sh found the same changes between `96c6d84` and"
                        + " `4f8b569`")
                .contains(ROW);
        // Untouched blocks are byte for byte as they were: only four metadata rows and the new entry differ
        String expected = before.replace(
                        "| Reviewed at head | `" + HEAD.hex() + "` |", "| Reviewed at head | `" + REBASED.hex() + "` |")
                .replace(
                        "| Head committed | 2026-01-09 11:00:00 +00:00 |",
                        "| Head committed | 2026-01-11 10:00:00 +00:00 |")
                .replace("| Review performed | 2026-01-10 |", "| Review performed | 2026-12-07 |")
                .replace("### 2026-01-10 - initial review", entry + "### 2026-01-10 - initial review");
        assertThat(after).isEqualTo(expected);
        assertThat(DocumentedRulesLint.check(after, PR)).isEmpty();
        assertThat(context.stages()).containsKeys(CarryForwardHandler.PROMOTE, CarryForwardHandler.ANCHORS);
        assertThat(ExportBackups.of(harness.target(), job, ExportBackups.CARRY)).hasContent(before);
        // Nothing was pending, so no export ran and kept a backup of its own
        assertThat(ExportBackups.of(harness.target(), job)).doesNotExist();
    }

    @Test
    void theCarriedFilePassesTheLintAgainstTheFileAsRead() {
        harness.carry();

        // The handler's last lint call was the carried file with --previous
        String carried = harness.rules.seen.getLast();
        assertThat(carried).isEqualTo(harness.fileText());
        assertThat(harness.rules.seen).hasSizeGreaterThanOrEqualTo(2);
    }

    @Test
    void theBaseShaIsTheMergeBaseOfTheNewHead() {
        CommitSha newBase = CommitSha.of("98d2389aee156c33433c0975ebfd57d8e5453add");
        harness.synced(REBASED, newBase);

        assertThat(harness.carry().status()).isEqualTo(JobStatus.SUCCEEDED);

        assertThat(harness.fileText()).contains("| Base SHA | `" + newBase.hex() + "` |");
    }

    @Test
    void anchorsLandOnTheNewHead() {
        assertThat(harness.anchors("101-W1")).isNotEmpty().allMatch(a -> a.startsWith(HEAD.hex()));

        CarryOutcome outcome = harness.carry();

        assertThat(harness.anchors("101-W1")).containsExactly(REBASED.hex() + " scripts/build.sh:3-3");
        assertThat(outcome.reason()).contains("1 finding(s) re-mapped: 0 anchor(s) moved, 0 lost");
    }

    @Test
    void anAnchorWhoseLinesMovedIsCountedMoved() throws IOException {
        String script = CarryHarness.buildScriptAt(HEAD);
        Map.Entry<Path, CommitSha> clone =
                CarryHarness.cloneWithBuildScript(temp.resolve("moved"), "# a comment the rebase brought\n" + script);
        try (CarryHarness moved = new CarryHarness(temp.resolve("h"), clone.getKey())) {
            moved.syncedAt(clone.getValue(), RebaseResult.REBASE_ONLY);

            CarryOutcome outcome = moved.carry();

            assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(outcome.reason()).contains("1 anchor(s) moved, 0 lost");
            assertThat(moved.anchors("101-W1")).containsExactly(clone.getValue().hex() + " scripts/build.sh:4-4");
        }
    }

    @Test
    void anAnchorWhoseLinesChangedIsCountedLost() throws IOException {
        String script = CarryHarness.buildScriptAt(HEAD);
        List<String> lines = script.lines().toList();
        StringBuilder changed = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            changed.append(i == 2 ? "echo something else entirely" : lines.get(i))
                    .append('\n');
        }
        Map.Entry<Path, CommitSha> clone = CarryHarness.cloneWithBuildScript(temp.resolve("lost"), changed.toString());
        try (CarryHarness lost = new CarryHarness(temp.resolve("h"), clone.getKey())) {
            lost.syncedAt(clone.getValue(), RebaseResult.REBASE_ONLY);

            CarryOutcome outcome = lost.carry();

            assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(outcome.reason()).contains("0 anchor(s) moved, 1 lost");
        }
    }

    @Test
    void itRunsNoAiAndReportsNoCost() {
        CarryContext context = new CarryContext();
        CarryForwardHandler handler = harness.handler();

        handler.carry(harness.carryJob(), "", context);

        assertThat(handler.isDeterministic()).isTrue();
        assertThat(handler.stages()).containsExactly("promote", "anchors");
        assertThat(context.aiReports).hasValue(0);
    }

    @Test
    void eventsSayItStartedAndHowItEnded() {
        JobId job = harness.carryJob();

        harness.handler().carry(job, "{}", new CarryContext());

        assertThat(harness.events.types(job)).containsExactly("carry-started", "review-log-entry", "carry-outcome");
        assertThat(lastEvent(job).summary())
                .startsWith("succeeded: CARRIED_FORWARD: PR 101 carried forward from"
                        + " 96c6d84 to 4f8b569, 1 log row(s) kept");
    }

    @Test
    void pendingEditsAreExportedFirstInTheSameJob() {
        PendingEdit severity = recorded(harness.edits.changeSeverity(harness.key("101-W1"), Severity.BLOCKER, "joao"));
        JobId job = harness.carryJob();

        CarryOutcome outcome = harness.handler().carry(job, "{}", new CarryContext());

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(outcome.reason()).contains("| export first: succeeded: EXPORTED");
        assertThat(harness.events.types(job))
                .containsExactly(
                        "carry-started",
                        "export-started",
                        "review-log-entry",
                        "export-outcome",
                        "review-log-entry",
                        "carry-outcome");
        // FIX-27: the history pairs the job with exactly the two entries it wrote, in the order written (UX3-4)
        assertThat(harness.events.events().stream()
                        .filter(e -> e.job().equals(job) && e.type().equals("review-log-entry"))
                        .map(JobEvent::summary))
                .containsExactly(
                        "2026-12-07 human pass @ 96c6d84847, entry 2 of the log",
                        "2026-12-07 human pass @ 4f8b569e6a, entry 3 of the log");
        assertThat(harness.db
                        .jdbc()
                        .sql("SELECT state || ' ' || exported_by_job FROM pending_edit WHERE id = ?")
                        .param(severity.id().value())
                        .query(String.class)
                        .single())
                .isEqualTo("EXPORTED " + job.value());
        String text = harness.fileText();
        // The carry's entry is the newest, over the export's, and keeps the severity the export wrote
        int carried = text.indexOf("human pass @ `4f8b569e6a`");
        int exported = text.indexOf("human pass @ `96c6d84847`");
        assertThat(carried).isPositive().isLessThan(exported);
        assertThat(text).contains("- **Severity:** Blocker").contains(ROW);
        assertThat(DocumentedRulesLint.check(text, PR)).isEmpty();
    }

    @Test
    void aSubstantiveVerdictIsRefused() {
        harness.syncedAt(REBASED, RebaseResult.SUBSTANTIVE);

        assertRefused("NOT_REBASE_ONLY", "SUBSTANTIVE");
    }

    @Test
    void anUnreachableVerdictIsRefused() {
        harness.syncedAt(REBASED, RebaseResult.UNREACHABLE);

        assertRefused("NOT_REBASE_ONLY", "UNREACHABLE");
    }

    @Test
    void noVerdictForTheLatestHeadIsRefused() {
        harness.synced(CommitSha.of("ce96b7f03c29b216d773e6622df1b399e736d7c8"));

        assertRefused("NO_VERDICT", "Sync the PR first");
    }

    @Test
    void aVerdictAgainstAnotherHeadThanTheReviewedOneIsRefused() {
        CommitSha synced = CommitSha.of("0123456789abcdef0123456789abcdef01234567");
        harness.synced(synced);
        harness.verdicts.record(new RebaseRecord(
                PR,
                CommitSha.of("ce96b7f03c29b216d773e6622df1b399e736d7c8"),
                synced,
                RebaseResult.REBASE_ONLY,
                harness.clock.instant()));

        assertRefused("NO_VERDICT", "against the reviewed head 96c6d84");
    }

    @Test
    void aQueuedOrRunningReviewIsRefused() {
        harness.job(JobType.REVIEW, "{}", JobStatus.QUEUED, "");

        assertRefused("REVIEW_RUNNING", "queued");
    }

    @Test
    void aReviewThatEndedDoesNotStopIt() {
        harness.job(JobType.REVIEW, "{}", JobStatus.SUCCEEDED, HEAD.hex());

        assertThat(harness.carry().status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void aFileThatFailsTheLintIsRefused() {
        harness.lint = (file, pr, version, previous) ->
                LintResult.failed(List.of(LintViolation.of("R030", "no Not verified section")), "R030");

        assertRefused("FILE_FAILS_LINT", "R030: no Not verified section");
    }

    @Test
    void aLinterThatRejectsTheHumanPassIsRefused() {
        harness.probe = () ->
                new LinterProbe.HumanPass(LinterProbe.Support.REJECTED, "before SKL-2", "sha", List.of("R020: kind"));

        assertRefused("LINTER_REJECTS_HUMAN_PASS", "before SKL-2");
    }

    @Test
    void anAlreadyCurrentReviewIsRefused() {
        harness.synced(HEAD);

        assertRefused("ALREADY_CURRENT", "96c6d84");
    }

    @Test
    void aJobForAnotherHeadThanTheLatestSyncedIsRefused() {
        String before = harness.fileText();
        JobId job = harness.job(JobType.CARRY_FORWARD, "{}", JobStatus.RUNNING, HEAD.hex());

        CarryOutcome outcome = harness.handler().carry(job, "{}", new CarryContext());

        assertThat(outcome.code()).isEqualTo("HEAD_MOVED");
        assertThat(harness.fileText()).isEqualTo(before);
    }

    @Test
    void paramsAreRefused() {
        CarryOutcome outcome = harness.handler().carry(harness.carryJob(), "{\"from\": \"x\"}", new CarryContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).isEqualTo("INVALID_PARAMS");
    }

    @Test
    void aFileChangedDuringTheJobNeedsAttentionAndIsLeftAsTheOtherWriterLeftIt() throws IOException {
        String edited = harness.fileText() + "\nA line the user wrote meanwhile.\n";
        DocumentedRulesLint rules = harness.rules;
        harness.lint = (file, pr, version, previous) -> {
            if (previous.isPresent()) {
                write(harness.target(), edited);
            }
            return rules.lint(file, pr, version, previous);
        };
        JobId job = harness.carryJob();
        CarryContext context = new CarryContext();

        CarryOutcome outcome = harness.handler().carry(job, "{}", context);

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.code()).isEqualTo("CONFLICT");
        assertThat(harness.fileText()).isEqualTo(edited);
        assertThat(harness.events.types(job)).containsExactly("carry-started", "carry-conflict", "carry-outcome");
        assertThat(harness.events.events().stream()
                        .filter(e -> e.type().equals("carry-conflict"))
                        .findFirst()
                        .orElseThrow()
                        .summary())
                .contains("A line the user wrote meanwhile.");
        assertThat(context.stages()).isEmpty();
        assertThat(ExportBackups.of(harness.target(), job, ExportBackups.CARRY)).doesNotExist();
    }

    @Test
    void aCarriedFileThatFailsTheLintNeedsAttentionAndWritesNothing() {
        String before = harness.fileText();
        DocumentedRulesLint rules = harness.rules;
        harness.lint = (file, pr, version, previous) -> previous.isPresent()
                ? LintResult.failed(List.of(LintViolation.of("R099", "a rule the carry broke")), "R099")
                : rules.lint(file, pr, version, previous);

        CarryOutcome outcome = harness.carry();

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.code()).isEqualTo("LINT_FAILED");
        assertThat(outcome.reason()).contains("R099: a rule the carry broke");
        assertThat(harness.fileText()).isEqualTo(before);
    }

    @Test
    void aCancelBeforeThePromotionWritesNothing() {
        String before = harness.fileText();
        CarryContext context = new CarryContext();
        DocumentedRulesLint rules = harness.rules;
        harness.lint = (file, pr, version, previous) -> {
            if (previous.isPresent()) {
                context.cancel();
            }
            return rules.lint(file, pr, version, previous);
        };

        CarryOutcome outcome = harness.handler().carry(harness.carryJob(), "{}", context);

        assertThat(outcome.status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(harness.fileText()).isEqualTo(before);
    }

    @Test
    void aMergeThatFailsAfterThePromotionIsDoneAgainOnTheResume() {
        harness.remapper = (pr, view, job) -> {
            throw new IllegalStateException("database locked");
        };
        JobId job = harness.carryJob();
        CarryContext context = new CarryContext();

        CarryOutcome failed = harness.handler().carry(job, "{}", context);

        assertThat(failed.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(failed.code()).isEqualTo("MERGE_FAILED");
        assertThat(context.stages()).containsOnlyKeys(CarryForwardHandler.PROMOTE);
        String carried = harness.fileText();
        assertThat(carried).contains(ROW);
        assertThat(harness.anchors("101-W1")).allMatch(a -> a.startsWith(HEAD.hex()));

        harness.remapper = harness.merger;
        CarryOutcome resumed = harness.handler().carry(job, "{}", context);

        assertThat(resumed.status()).as(resumed.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(resumed.reason()).contains("from 96c6d84 to 4f8b569");
        assertThat(harness.fileText()).isEqualTo(carried);
        assertThat(harness.anchors("101-W1")).containsExactly(REBASED.hex() + " scripts/build.sh:3-3");
    }

    @Test
    void aCarryThatPromotedBeforeARestartIsNotWrittenTwice() {
        assertThat(harness.carry().status()).isEqualTo(JobStatus.SUCCEEDED);
        String carried = harness.fileText();

        // A new job, or one whose stage was lost: the file is already carried to the head
        CarryOutcome again = harness.carry();

        assertThat(again.status()).as(again.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(again.code()).isEqualTo(CarryForwardHandler.ALREADY_CARRIED);
        assertThat(harness.fileText()).isEqualTo(carried);
    }

    @Test
    void aJobThatEndedBeforeARestartIsNotRunAgain() {
        CarryContext context = new CarryContext();
        context.completeStage(CarryForwardHandler.ANCHORS, Optional.of("done before"));
        String before = harness.fileText();

        CarryOutcome outcome = harness.handler().carry(harness.carryJob(), "{}", context);

        assertThat(outcome.code()).isEqualTo("ALREADY_DONE");
        assertThat(outcome.reason()).isEqualTo("done before");
        assertThat(harness.fileText()).isEqualTo(before);
    }

    @Test
    void handleThrowsTheOutcomeForAnythingButSuccess() throws Exception {
        harness.syncedAt(REBASED, RebaseResult.SUBSTANTIVE);
        CarryForwardHandler handler = harness.handler();

        assertThatThrownBy(() -> handler.handle(harness.carryJob(), "{}", new CarryContext()))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.FAILED);
                    assertThat(e.outcome().reason()).startsWith("NOT_REBASE_ONLY: ");
                });

        harness.syncedAt(REBASED, RebaseResult.REBASE_ONLY);
        handler.handle(harness.carryJob(), "{}", new CarryContext());
        assertThat(harness.fileText()).contains(ROW);
    }

    @Test
    void anExportThatFailsTheLintStopsTheCarryWithTheEditsPending() {
        PendingEdit severity = recorded(harness.edits.changeSeverity(harness.key("101-W1"), Severity.BLOCKER, "joao"));
        String before = harness.fileText();
        DocumentedRulesLint rules = harness.rules;
        AtomicInteger staged = new AtomicInteger();
        // The export's staged file is the first linted against a previous one
        harness.lint = (file, pr, version, previous) -> previous.isPresent() && staged.getAndIncrement() == 0
                ? LintResult.failed(List.of(LintViolation.of("R022", "no row")), "R022")
                : rules.lint(file, pr, version, previous);

        CarryOutcome outcome = harness.carry();

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.code()).isEqualTo("EXPORT_LINT_FAILED");
        assertThat(harness.fileText()).isEqualTo(before);
        assertThat(harness.edits.pending(PR)).extracting(PendingEdit::id).containsExactly(severity.id());
    }

    @Test
    void aResumableReviewIsRefused() {
        JobId stopped = harness.job(JobType.REVIEW, "{}", JobStatus.BUDGET_EXCEEDED, HEAD.hex());
        Path dir = temp.resolve("runs").resolve(stopped.value());
        createDirectories(dir);
        harness.db
                .jdbc()
                .sql("INSERT INTO review_run (job_id, pr, head_sha, merge_base, run_dir, status, started_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)")
                .param(stopped.value())
                .param(PR.value())
                .param(HEAD.hex())
                .param(CarryHarness.MERGE_BASE.hex())
                .param(dir.toString())
                .param(JobStatus.BUDGET_EXCEEDED.name())
                .param(harness.clock.instant().toString())
                .update();

        assertRefused("REVIEW_RESUMABLE", stopped.value());
    }

    @Test
    void noReviewFileIsRefused() throws IOException {
        Files.delete(harness.target());

        CarryOutcome outcome = harness.carry();

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).isEqualTo("NO_REVIEW_FILE");
    }

    @Test
    void aHeadTheCloneDoesNotHaveIsRefused() {
        harness.syncedAt(CommitSha.of("0123456789abcdef0123456789abcdef01234567"), RebaseResult.REBASE_ONLY);

        assertRefused("HEAD_NOT_FOUND", "0123456789abcdef0123456789abcdef01234567");
    }

    @Test
    void aLinterThatCannotRunIsRefused() {
        harness.lint = (file, pr, version, previous) -> LintResult.linterError("python3 not found");

        assertRefused("LINTER_ERROR", "python3 not found");
    }

    @Test
    void aJobWithNoRowOrNoPrIsRefused() {
        assertThat(harness.handler()
                        .carry(JobId.of(harness.ids.next()), "{}", new CarryContext())
                        .code())
                .isEqualTo("JOB_NOT_FOUND");
        JobId noPr = harness.carryJob();
        harness.jobs.computeIfPresent(
                noPr,
                (id, job) -> new Job(
                        job.id(),
                        job.type(),
                        OptionalInt.empty(),
                        job.headSha(),
                        job.params(),
                        job.paramsHash(),
                        job.status(),
                        job.priority(),
                        job.attempt(),
                        job.sessionId(),
                        job.model(),
                        job.effort(),
                        job.cliVersion(),
                        job.skillHash(),
                        job.cost(),
                        job.tokensIn(),
                        job.tokensOut(),
                        job.turns(),
                        job.created(),
                        job.started(),
                        job.finished(),
                        job.error()));
        assertThat(harness.handler().carry(noPr, "{}", new CarryContext()).code())
                .isEqualTo("NO_PR");
    }

    private void assertRefused(String code, String reasonPart) {
        String before = harness.fileText();
        JobId job = harness.carryJob();

        CarryOutcome outcome = harness.handler().carry(job, "{}", new CarryContext());

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).isEqualTo(code);
        assertThat(outcome.reason()).contains(reasonPart);
        assertThat(harness.fileText()).isEqualTo(before);
        assertThat(harness.events.types(job)).containsExactly("carry-outcome");
        assertThat(lastEvent(job).summary()).startsWith("failed: " + code + ": ");
    }

    private JobEvent lastEvent(JobId job) {
        return harness.events.events().stream()
                .filter(e -> e.job().equals(job))
                .reduce((a, b) -> b)
                .orElseThrow();
    }

    private static PendingEdit recorded(EditOutcome outcome) {
        if (outcome instanceof EditOutcome.Recorded recorded) {
            return recorded.edit();
        }
        throw new AssertionError("refused: " + outcome);
    }

    private static void createDirectories(Path dir) {
        try {
            Files.createDirectories(dir);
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
