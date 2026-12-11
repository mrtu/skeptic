package dev.joao.skeptic.workflows.carry;

import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.findings.Promoter;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.export.ExportBackups;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobOutcome;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.reviewfile.ReviewFileWriter;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import dev.joao.skeptic.workflows.export.ExportOutcome;
import dev.joao.skeptic.workflows.internal.carry.CarriedFile;
import dev.joao.skeptic.workflows.internal.carry.CommitTimes;
import dev.joao.skeptic.workflows.internal.export.PrExport;
import dev.joao.skeptic.workflows.internal.review.LogEntryEvents;
import dev.joao.skeptic.workflows.internal.review.ReviewFiles;
import dev.joao.skeptic.workflows.review.JobLookup;
import dev.joao.skeptic.workflows.review.ResumableReviews;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@code CARRY_FORWARD} job (UX §3.3, DESIGN §7.8 step 3): moves a PR's review to a head that
 * {@code rebase_check.sh} found to be a rebase with the same changes, with no AI. Deterministic, no {@code claude}
 * process, no cost.
 *
 * <p>Refused ({@code FAILED} with a reason code, nothing written) unless the PR's latest synced head has a
 * {@code REBASE_ONLY} verdict against the review file's {@code Reviewed at head}, the file passes the linter as it is,
 * the linter accepts a {@code human pass} entry, and no review of the PR is queued, running or resumable.
 *
 * <p>Then, under the PR writer lock the queue holds for this job type ({@link JobType#writesReviewFile()}):
 *
 * <ol>
 *   <li>the PR's pending edits are exported first, as the review job does ({@link PrExport}), and the file is read
 *       again
 *   <li>{@link CarriedFile}: {@code Reviewed at head}, {@code Head committed} and {@code Base SHA} set to the new head,
 *       and one {@code human pass} entry with a row per id keeping its disposition. Nothing else changes
 *   <li>the result is linted against the file as read ({@code --previous}) and promoted with the byte check. A file
 *       changed underneath ends {@code NEEDS_ATTENTION: CONFLICT} with the three-way diff in a {@code carry-conflict}
 *       event, the file untouched. The bytes replaced are kept in {@link ExportBackups}, as an export keeps them
 *   <li>stage {@value #PROMOTE}, then the findings are merged from the promoted file ({@link FindingMerger}), which
 *       re-maps the anchors of each finding to the new head through the app's {@code AnchorService}. Moved and lost
 *       anchors are counted from the stored statuses. Stage {@value #ANCHORS}
 * </ol>
 *
 * <p>Events: {@code carry-started}, the export's own events, {@code carry-conflict}, and {@code carry-outcome}
 * ({@code <status>: <code>: <reason>}).
 */
public final class CarryForwardHandler implements JobHandler {
    /** Recorded once the carried file is promoted. Its payload is {@code <from> <to>}. */
    public static final String PROMOTE = "promote";

    /** Recorded once the findings were merged from the carried file. Its payload is the outcome's reason. */
    public static final String ANCHORS = "anchors";

    /** The code of a carry that wrote the file. */
    public static final String CARRIED_FORWARD = "CARRIED_FORWARD";

    /**
     * The code of a job that found the file already carried to the head (by another job, or by itself before a
     * restart) and only re-mapped the anchors: no second carry shows in the history (wave UXa review, UX1-6).
     */
    public static final String ALREADY_CARRIED = "ALREADY_CARRIED";

    /** How long the job waits for the linter probe (as the review's export does). */
    static final Duration PROBE_WAIT = Duration.ofSeconds(90);

    /** The longest three-way diff a {@code carry-conflict} event carries. */
    static final int DIFF_LIMIT = 64 * 1024;

    private static final System.Logger log = System.getLogger(CarryForwardHandler.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern SHA40 = Pattern.compile("[0-9a-f]{40}");
    private static final Pattern PROMOTED = Pattern.compile("([0-9a-f]{40}) ([0-9a-f]{40})");

    /**
     * What the handler reads and writes through.
     *
     * @param jobs the job's own row
     * @param prJobs the jobs of a PR, to refuse while one of its reviews is queued or running
     * @param resumable the PR's review that can still be resumed, which the carried file would make conflict (W-3)
     * @param lint the user's {@code review_lint.py}, as the exporter runs it
     * @param probe whether the linter accepts a {@code human pass} entry (W-1)
     * @param merger the app's merger with an anchor service, which re-maps the anchors
     * @param anchorStatuses the stored status of each anchor of a finding ({@code FindingsModule.anchorStatuses})
     * @param commitTimes when a commit was committed ({@link #commitTimes})
     */
    public record Ports(
            JobLookup jobs,
            Function<PrNumber, List<Job>> prJobs,
            PrSnapshots snapshots,
            RebaseVerdicts verdicts,
            ResumableReviews resumable,
            Exporter exporter,
            PendingEdits edits,
            ExportLint lint,
            LinterProbe probe,
            Promoter promoter,
            FindingMerger merger,
            Function<FindingKey, List<Optional<AnchorStatus>>> anchorStatuses,
            Function<CommitSha, Optional<OffsetDateTime>> commitTimes,
            JobEvents events,
            Clock clock) {}

    private final Path reviewsDir;
    private final Ports ports;
    private final PrExport export;

    /** @param reviewsDir where the PR's review file is, as the review and export jobs find it */
    public CarryForwardHandler(Path reviewsDir, Ports ports) {
        this.reviewsDir = reviewsDir;
        this.ports = ports;
        this.export = new PrExport(
                reviewsDir, LogEntryKind.HUMAN_PASS, ports.exporter(), ports.edits(), ports.events(), Actor::carryJob);
    }

    /** When a commit of the clone at {@code clone} was committed, read with {@code git show}. */
    public static Function<CommitSha, Optional<OffsetDateTime>> commitTimes(
            ProcessRunner runner, Path clone, Map<String, String> environment) {
        return new CommitTimes(runner, clone, environment);
    }

    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        CarryOutcome outcome = carry(job, params, context);
        switch (outcome.status()) {
            case SUCCEEDED, CANCELLED -> {
                // The queue records SUCCEEDED on return, and a cancel has already set the status
            }
            default -> throw new JobOutcomeException(new JobOutcome(outcome.status(), outcome.reasonText()));
        }
    }

    @Override
    public boolean isDeterministic() {
        return true;
    }

    @Override
    public List<String> stages() {
        return List.of(PROMOTE, ANCHORS);
    }

    /** Runs the carry forward and returns how it ended, emitting it as a {@code carry-outcome} event. */
    public CarryOutcome carry(JobId job, String params, JobContext context) {
        CarryOutcome outcome;
        try {
            outcome = run(job, params, context);
        } catch (IOException | RuntimeException e) {
            log.log(System.Logger.Level.ERROR, "Carry forward " + job + " failed", e);
            outcome = CarryOutcome.failed("INTERNAL_ERROR", String.valueOf(e.getMessage()));
        }
        ports.events().emit(job, "carry-outcome", outcome.describe());
        return outcome;
    }

    private CarryOutcome run(JobId job, String params, JobContext context) throws IOException {
        Optional<Job> row = ports.jobs().find(job);
        if (row.isEmpty()) {
            return CarryOutcome.failed("JOB_NOT_FOUND", "no job " + job);
        }
        if (row.get().prNumber().isEmpty()) {
            return CarryOutcome.failed("NO_PR", "a carry forward needs a PR number");
        }
        PrNumber pr = PrNumber.of(row.get().prNumber().getAsInt());
        Optional<String> invalid = invalidParams(params);
        if (invalid.isPresent()) {
            return CarryOutcome.failed("INVALID_PARAMS", invalid.get());
        }
        if (context.isStageComplete(ANCHORS)) {
            // A restart after the carry ended and before the queue recorded it
            return CarryOutcome.succeeded(
                    "ALREADY_DONE", context.resumeData(ANCHORS).orElse("the carry forward ended before a restart"));
        }
        if (context.isStageComplete(PROMOTE)) {
            Matcher heads = PROMOTED.matcher(context.resumeData(PROMOTE).orElse(""));
            if (!heads.matches()) {
                return CarryOutcome.failed("INTERNAL_ERROR", "the promote stage recorded no heads");
            }
            return remapAfterRestart(job, pr, CommitSha.of(heads.group(2)), context);
        }
        if (context.isCancelled()) {
            return new CarryOutcome(JobStatus.CANCELLED, "CANCELLED", "cancelled before the carry forward started");
        }

        Optional<Job> review = ports.prJobs().apply(pr).stream()
                .filter(j -> j.type() == JobType.REVIEW && !j.status().isTerminal())
                .findFirst();
        if (review.isPresent()) {
            return CarryOutcome.failed(
                    "REVIEW_RUNNING",
                    "review " + review.get().id() + " of PR " + pr.value() + " is "
                            + review.get().status().name().toLowerCase(Locale.ROOT)
                            + ": it reviews the new head itself, so nothing is carried forward");
        }
        Optional<ResumableReviews.Resumable> resumable = ports.resumable().of(pr);
        if (resumable.isPresent()) {
            return CarryOutcome.failed(ResumableReviews.CODE, resumable.get().reason());
        }

        Optional<ReviewFiles.ExistingReview> existing;
        try {
            existing = ReviewFiles.existing(reviewsDir, pr);
        } catch (ReviewFiles.AmbiguousReviewFile e) {
            return CarryOutcome.failed("AMBIGUOUS_REVIEW_FILE", String.valueOf(e.getMessage()));
        }
        if (existing.isEmpty()) {
            return CarryOutcome.failed(
                    "NO_REVIEW_FILE", "PR " + pr.value() + " has no review file in " + reviewsDir + " to carry");
        }
        Path target = reviewsDir.resolve(existing.get().name());
        Optional<ReviewFile> asRead = parse(existing.get().bytes());
        Optional<Metadata> metadata = asRead.flatMap(f -> f.buildView().metadata());
        Optional<CommitSha> reviewed = metadata.flatMap(m -> sha(m.reviewedAtHead()));
        if (asRead.isEmpty() || reviewed.isEmpty()) {
            return CarryOutcome.failed("NO_REVIEWED_HEAD", target + " names no full Reviewed at head");
        }

        Optional<PrSnapshot> latest = ports.snapshots().latest(pr);
        if (latest.isEmpty()) {
            return CarryOutcome.failed("NO_SNAPSHOT", "PR " + pr.value() + " was never synced");
        }
        CommitSha head = latest.get().head();
        Optional<String> pinned = row.get().headSha().filter(h -> !h.isBlank());
        if (pinned.isPresent() && !pinned.get().equals(head.hex())) {
            return CarryOutcome.failed(
                    "HEAD_MOVED", "the job was for head " + pinned.get() + ", the latest synced head is " + head.hex());
        }
        if (head.equals(reviewed.get())) {
            if (CarriedFile.isCarriedTo(asRead.get(), head)) {
                // Carried already: by a carry that promoted and stopped before it recorded the promotion, or by
                // another job. Only the anchors are left, and the code says nothing new was carried (UX1-6)
                return remap(job, pr, target, head, ALREADY_CARRIED, context);
            }
            return CarryOutcome.failed(
                    "ALREADY_CURRENT", "the review is already at the latest synced head " + short7(head));
        }

        // The verdict for this pair, not the newest for the head against whatever (UXC-1)
        Optional<RebaseRecord> verdict = ports.verdicts().forPair(pr, reviewed.get(), head);
        if (verdict.isEmpty()) {
            return CarryOutcome.failed(
                    "NO_VERDICT",
                    "no rebase_check.sh verdict for " + short7(head) + " against the reviewed head "
                            + short7(reviewed.get()) + ". Sync the PR first");
        }
        // The check compared from a base: it must be the file's, not one a caller chose (UX1-7)
        Optional<CommitSha> fileBase = metadata.flatMap(Metadata::baseSha).flatMap(CarryForwardHandler::sha);
        if (verdict.get().fromBase().isPresent() && !verdict.get().fromBase().equals(fileBase)) {
            return CarryOutcome.failed(
                    "NO_VERDICT",
                    "the rebase_check.sh verdict for " + short7(head) + " was checked against base "
                            + short7(verdict.get().fromBase().get()) + ", and the review file's Base SHA is "
                            + fileBase.map(CarryForwardHandler::short7).orElse("not a full SHA")
                            + ". Sync the PR again");
        }
        if (verdict.get().result() != RebaseResult.REBASE_ONLY) {
            return CarryOutcome.failed(
                    "NOT_REBASE_ONLY",
                    "rebase_check.sh found " + short7(head) + " "
                            + verdict.get().result() + " against " + short7(reviewed.get())
                            + ": the changes need a re-review");
        }
        Optional<OffsetDateTime> committed = ports.commitTimes().apply(head);
        if (committed.isEmpty()) {
            return CarryOutcome.failed("HEAD_NOT_FOUND", "the main clone has no commit " + head.hex());
        }
        CarriedFile.Target to =
                new CarriedFile.Target(reviewed.get(), head, latest.get().mergeBase(), committed.get());
        LocalDate skillVersion = metadata.flatMap(Metadata::skillVersion).orElse(LocalDate.now(ports.clock()));

        Path dir = Files.createTempDirectory("skeptic-carry-");
        try {
            Path previous =
                    Files.write(dir.resolve("previous.md"), existing.get().bytes());
            LintResult asItIs = ports.lint().lint(previous, pr, skillVersion, Optional.empty());
            switch (asItIs.outcome()) {
                case FAILED -> {
                    return CarryOutcome.failed(
                            "FILE_FAILS_LINT",
                            target + " fails the linter as it is, so it is not carried: " + violations(asItIs));
                }
                case LINTER_ERROR -> {
                    return CarryOutcome.failed("LINTER_ERROR", "the linter could not run: " + asItIs.rawOutput());
                }
                case PASSED -> {}
            }
            LinterProbe.HumanPass probe = ports.probe().humanPass(PROBE_WAIT);
            if (!probe.accepted()) {
                return CarryOutcome.failed(
                        "LINTER_REJECTS_HUMAN_PASS",
                        "the linter does not accept the human pass entry a carry forward writes: " + probe.detail());
            }

            ports.events()
                    .emit(
                            job,
                            "carry-started",
                            "PR " + pr.value() + " from " + short7(reviewed.get()) + " to " + short7(head)
                                    + ", rebase_check.sh found the same changes");

            // Export first, as the review job does (DESIGN §7.8 step 2), under the same writer lock
            PrExport.Attempt attempt = export.run(pr, job);
            ExportOutcome exported = PrExport.outcome(attempt, pr, reviewsDir);
            if (attempt instanceof PrExport.Attempt.Ran) {
                // Whatever the carry does next, what the export did is said (UX1-4)
                ports.events().emit(job, "export-outcome", exported.describe());
            }
            if (exported.status() != JobStatus.SUCCEEDED) {
                return new CarryOutcome(
                        exported.status(),
                        "EXPORT_" + exported.code(),
                        "the export of the pending edits before the carry forward did not end well, nothing was"
                                + " carried: " + exported.reason());
            }
            CarryOutcome carried =
                    carryExported(job, pr, context, target, existing.get().name(), to, skillVersion, dir);
            // Whatever the carry did next, the outcome says what the export before it did (UX1-4)
            return attempt instanceof PrExport.Attempt.Ran
                    ? carried.withNote(" | export first: " + exported.describe())
                    : carried;
        } finally {
            deleteTree(dir);
        }
    }

    /** The carry once the pending edits were exported: read again, build, lint, promote and re-map. */
    private CarryOutcome carryExported(
            JobId job,
            PrNumber pr,
            JobContext context,
            Path target,
            String name,
            CarriedFile.Target to,
            LocalDate skillVersion,
            Path dir)
            throws IOException {
        // Read again: the export may have written the file
        Optional<ReviewFiles.ExistingReview> again = ReviewFiles.existing(reviewsDir, pr);
        if (again.isEmpty() || !again.get().name().equals(name)) {
            return CarryOutcome.needsAttention(
                    "REVIEW_FILE_CHANGED", target + " went or was renamed during the carry forward");
        }
        byte[] before = again.get().bytes();
        Optional<ReviewFile> file = parse(before);
        if (file.isEmpty()
                || !file.get()
                        .buildView()
                        .metadata()
                        .flatMap(m -> sha(m.reviewedAtHead()))
                        .equals(Optional.of(to.from()))) {
            return CarryOutcome.needsAttention(
                    "REVIEW_FILE_CHANGED",
                    target + " no longer says it was reviewed at " + to.from().hex());
        }
        CarriedFile.Built built = CarriedFile.carry(file.get(), to, LocalDate.now(ports.clock()));
        if (built instanceof CarriedFile.Built.Refused refused) {
            return CarryOutcome.failed("EDIT_REFUSED", String.join("; ", refused.reasons()));
        }
        CarriedFile.Built.Carried carried = (CarriedFile.Built.Carried) built;
        byte[] staged = ReviewFileWriter.create().write(carried.file());

        Path previous = Files.write(dir.resolve("previous.md"), before);
        Path stagedPath = Files.write(dir.resolve("staged.md"), staged);
        LintResult result = ports.lint().lint(stagedPath, pr, skillVersion, Optional.of(previous));
        switch (result.outcome()) {
            case FAILED -> {
                return CarryOutcome.needsAttention(
                        "LINT_FAILED",
                        "the carried file failed the linter, nothing was written: " + violations(result));
            }
            case LINTER_ERROR -> {
                return CarryOutcome.failed("LINTER_ERROR", "the linter could not run: " + result.rawOutput());
            }
            case PASSED -> {}
        }
        if (context.isCancelled()) {
            return new CarryOutcome(JobStatus.CANCELLED, "CANCELLED", "cancelled before the promotion");
        }

        // The carry's own backup, beside the one the export in this job kept of the file before it (UX1-3)
        ExportBackups.write(target, job, ExportBackups.CARRY, before);
        Promoter.PromotionResult promoted = ports.promoter().promote(staged, target, Optional.of(before));
        if (promoted instanceof Promoter.PromotionResult.Conflict(String diff)) {
            ExportBackups.remove(target, job, ExportBackups.CARRY);
            ports.events().emit(job, "carry-conflict", cut(diff));
            return CarryOutcome.needsAttention(
                    "CONFLICT",
                    target + " changed on disk during the carry forward, so nothing was written. The"
                            + " carry-conflict event has the three-way diff. Carry forward again");
        }
        // The carried entry, for the history to pair the job with it exactly (UX3-4)
        LogEntryEvents.emitWritten(ports.events(), job, Optional.of(before), staged);
        context.completeStage(
                PROMOTE, Optional.of(to.from().hex() + " " + to.to().hex()));
        return remapped(
                job,
                pr,
                carried.file().buildView(),
                short7(to.from()),
                to.to(),
                carried.rows(),
                CARRIED_FORWARD,
                context);
    }

    /** After a restart past the promotion: the anchors are re-mapped from the file on disk. */
    private CarryOutcome remapAfterRestart(JobId job, PrNumber pr, CommitSha to, JobContext context)
            throws IOException {
        Optional<ReviewFiles.ExistingReview> existing;
        try {
            existing = ReviewFiles.existing(reviewsDir, pr);
        } catch (ReviewFiles.AmbiguousReviewFile e) {
            return CarryOutcome.needsAttention("AMBIGUOUS_REVIEW_FILE", String.valueOf(e.getMessage()));
        }
        if (existing.isEmpty()) {
            return CarryOutcome.needsAttention(
                    "REVIEW_FILE_CHANGED",
                    "the carried review file of PR " + pr.value() + " is gone, its anchors were not re-mapped");
        }
        return remap(job, pr, reviewsDir.resolve(existing.get().name()), to, CARRIED_FORWARD, context);
    }

    /** The anchors re-mapped from a carried file already promoted to {@code to}. */
    private CarryOutcome remap(JobId job, PrNumber pr, Path target, CommitSha to, String code, JobContext context)
            throws IOException {
        Optional<ReviewFile> file = parse(Files.readAllBytes(target));
        if (file.isEmpty() || !CarriedFile.isCarriedTo(file.get(), to)) {
            return CarryOutcome.needsAttention(
                    "REVIEW_FILE_CHANGED",
                    target + " changed after the carry forward promoted it, its anchors were not re-mapped");
        }
        ReviewFileView view = file.get().buildView();
        int rows = view.logEntries().getFirst().dispositions().size();
        // Only the entry's opening names the head it came from, in its short form
        String from = CarriedFile.carriedFrom(file.get()).orElse("an earlier head");
        return remapped(job, pr, view, from, to, rows, code, context);
    }

    /** Merges the carried file, which re-maps every finding's anchors to the new head, and records the stage. */
    private CarryOutcome remapped(
            JobId job,
            PrNumber pr,
            ReviewFileView view,
            String from,
            CommitSha to,
            int rows,
            String code,
            JobContext context) {
        List<FindingMerger.MergedFinding> merged;
        try {
            merged = ports.merger().mergeAndPersist(pr, view, job, Actor.carryJob(job), EventOperation.CARRIED_FORWARD);
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.ERROR, "Carry forward " + job + " promoted and could not merge", e);
            return CarryOutcome.needsAttention(
                    "MERGE_FAILED",
                    "the review file was carried to " + short7(to) + " but its findings could not be re-mapped: "
                            + e.getMessage() + ". Carry forward again to re-map them");
        }
        Map<AnchorStatus, Long> statuses = merged.stream()
                .flatMap(f -> ports.anchorStatuses().apply(f.key()).stream())
                .flatMap(Optional::stream)
                .collect(Collectors.groupingBy(s -> s, Collectors.counting()));
        String counts = merged.size() + " finding(s) re-mapped: "
                + statuses.getOrDefault(AnchorStatus.MOVED, 0L) + " anchor(s) moved, "
                + statuses.getOrDefault(AnchorStatus.LOST, 0L) + " lost. No code was reviewed, no AI ran";
        String reason = code.equals(ALREADY_CARRIED)
                ? "PR " + pr.value() + " was already carried forward to " + short7(to) + " from " + from
                        + ", nothing was written, " + counts
                : "PR " + pr.value() + " carried forward from " + from + " to " + short7(to) + ", " + rows
                        + " log row(s) kept, " + counts;
        context.completeStage(ANCHORS, Optional.of(reason));
        return CarryOutcome.succeeded(code, reason);
    }

    /** Why the params are not empty or {@code {}}, if they aren't: a carry forward takes none. */
    static Optional<String> invalidParams(String params) {
        if (params.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode node = JSON.readTree(params);
            if (node.isObject() && node.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of("a carry forward takes no params, got " + CarryOutcome.cut(params, 200));
        } catch (JacksonException e) {
            return Optional.of("params are not JSON: " + CarryOutcome.cut(params, 200));
        }
    }

    private static Optional<ReviewFile> parse(byte[] bytes) {
        return ReviewFileParser.create().parse(bytes).file();
    }

    private static Optional<CommitSha> sha(String cell) {
        String value = cell.replace("`", "").strip().toLowerCase(Locale.ROOT);
        return SHA40.matcher(value).matches() ? Optional.of(CommitSha.of(value)) : Optional.empty();
    }

    private static String short7(CommitSha sha) {
        return CarriedFile.short7(sha);
    }

    private static String violations(LintResult result) {
        return result.violations().stream()
                .filter(LintViolation::isError)
                .map(v -> v.ruleId() + v.line().map(l -> " line " + l).orElse("") + ": " + v.message())
                .collect(Collectors.joining("; "));
    }

    static String cut(String text) {
        return text.length() <= DIFF_LIMIT
                ? text
                : text.substring(0, DIFF_LIMIT) + "\n[" + (text.length() - DIFF_LIMIT) + " more characters cut]";
    }

    private static void deleteTree(Path dir) {
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException | UncheckedIOException e) {
            // A temporary directory left behind is harmless, the system cleans it
        }
    }
}
