package dev.joao.skeptic.workflows.export;

import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.export.ExportResult;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobOutcome;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import dev.joao.skeptic.workflows.internal.export.PrExport;
import dev.joao.skeptic.workflows.review.JobLookup;
import dev.joao.skeptic.workflows.review.ReviewHandler;
import dev.joao.skeptic.workflows.review.ReviewOutcome;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * The review job with the export of DESIGN §7.8 step 2 in front: when a review starts for a PR with pending edits, the
 * edits are written into the review file first, so the agent reads the user's decisions in {@code previous.md}.
 *
 * <p>It wraps the review's {@link JobHandler} and exports inside the review job. In front of the {@link ReviewHandler}
 * it exports once the review's own checks passed (snapshot, facts, pre-flight, skill version, recording, budget), just
 * before the review records its run and reads the file (wave M2c review, F13-5): a review that ends before that point
 * leaves the file and the edits as they were, so a stopped review of the PR can still resume over the file it read. The
 * review's outcome carries the export's ({@code review-outcome} event, F13-2). In front of any other handler it
 * exports first. The queue has given the job the PR writer lock (DESIGN §5.3) for its whole run, so no other review or export
 * of the PR runs between the export and the review's read of the file, and nothing reaches the AI executor or the PR
 * lock twice. The edits are marked exported by the review job, and its events show the export.
 *
 * <p>Only a review's first run exports: a resumed run (a review run exists for the job) continues a session that has
 * read its {@code previous.md} already, and an export now would make its promotion conflict. Then:
 *
 * <ul>
 *   <li>No pending edit, no review file yet (a first review: added findings reach it through the plan) or an ambiguous
 *       file (the review reports it): the review runs as it would.
 *   <li>{@code Exported}, {@code NothingPending}: the review runs on the exported file.
 *   <li>{@code ReadOnly}: the file fails the lint, so it takes no export (DESIGN §7.8) and the review, which may fix
 *       it, runs with the edits still pending.
 *   <li>The linter does not accept a {@code human pass} entry ({@link LinterProbe}, before skill edit 2): no export is
 *       tried, an {@code export-skipped} event says why, and the review runs with the edits pending (W-1).
 *   <li>{@code LintFailed} and {@code Conflict} end the job {@code NEEDS_ATTENTION} ({@code EXPORT_LINT_FAILED},
 *       {@code EXPORT_CONFLICT}), {@code Refused} ends it {@code FAILED} ({@code EXPORT_REFUSED}), before
 *       {@code claude} starts: a review that ignored the user's decisions would spend the budget on a file the user
 *       has already changed their mind about. Nothing was written, the edits stay pending.
 * </ul>
 */
public final class ExportBeforeReview implements JobHandler {
    /**
     * What the export reads and writes through.
     *
     * @param runs the review runs, to tell a first run from a resume
     * @param exporter the app's one exporter, shared with the {@code export} job and the API
     * @param probe whether the linter accepts a {@code human pass} entry (W-1)
     */
    public record Ports(
            JobLookup jobs,
            ReviewRuns runs,
            Exporter exporter,
            PendingEdits edits,
            JobEvents events,
            LinterProbe probe) {

        /** Ports with no probe: every linter accepts the kind. For tests and earlier wiring. */
        public Ports(JobLookup jobs, ReviewRuns runs, Exporter exporter, PendingEdits edits, JobEvents events) {
            this(jobs, runs, exporter, edits, events, LinterProbe.accepting());
        }
    }

    private final JobHandler review;
    private final Ports ports;
    private final PrExport export;
    private final LogEntryKind kind;

    /**
     * @param review the review job's handler, which runs after the export
     */
    public ExportBeforeReview(JobHandler review, ExportSettings settings, Ports ports) {
        this.review = review;
        this.ports = ports;
        this.kind = settings.kind();
        this.export = new PrExport(
                settings.reviewsDir(),
                settings.kind(),
                ports.exporter(),
                ports.edits(),
                ports.events(),
                Actor::reviewJob);
    }

    /** The handler this one runs after its export. */
    public JobHandler review() {
        return review;
    }

    /** How long a review waits for the linter probe to answer (F13-4): two lint runs of up to 30 seconds each. */
    static final Duration PROBE_WAIT = Duration.ofSeconds(90);

    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        if (review instanceof ReviewHandler handler) {
            // F13-5: the review exports once its own checks passed, so one that ends before it runs writes nothing
            handler.handle(job, params, context, this::beforeFirstRun);
            return;
        }
        Optional<Step> step = exportFirst(job, context);
        if (step.isPresent() && step.get().ending().isPresent()) {
            Ending ending = step.get().ending().get();
            throw new JobOutcomeException(new JobOutcome(ending.status(), ending.code() + ": " + ending.reason()));
        }
        review.handle(job, params, context);
    }

    /** The export of a new review, once its checks passed (F13-5). */
    private ReviewHandler.Before beforeFirstRun(JobId job, PrNumber pr, JobContext context) throws IOException {
        Optional<Step> step = export(job, pr);
        Optional<String> said = step.flatMap(Step::said);
        if (step.isPresent() && step.get().ending().isPresent()) {
            Ending ending = step.get().ending().get();
            return ReviewHandler.Before.end(said, ReviewOutcome.of(ending.status(), ending.code(), ending.reason()));
        }
        return ReviewHandler.Before.goOn(said);
    }

    /** A review that must not run after its export, and why. */
    private record Ending(JobStatus status, String code, String reason) {}

    /**
     * What the export did.
     *
     * @param said its outcome or why it was skipped, for the review's outcome (F13-2)
     */
    private record Step(Optional<String> said, Optional<Ending> ending) {}

    private Optional<Step> exportFirst(JobId job, JobContext context) throws IOException {
        if (context.isCancelled() || ports.runs().find(job).isPresent()) {
            return Optional.empty();
        }
        Optional<PrNumber> pr = ports.jobs()
                .find(job)
                .map(Job::prNumber)
                .filter(n -> n.isPresent())
                .map(n -> PrNumber.of(n.getAsInt()));
        if (pr.isEmpty()) {
            // The review reports a missing job or PR itself
            return Optional.empty();
        }
        return export(job, pr.get());
    }

    private Optional<Step> export(JobId job, PrNumber pr) throws IOException {
        if (kind == LogEntryKind.HUMAN_PASS && !ports.edits().pending(pr).isEmpty()) {
            LinterProbe.HumanPass probe = ports.probe().humanPass(PROBE_WAIT);
            if (!probe.accepted()) {
                // W-1: the export would fail the lint and stop every review of the PR. The review runs with the
                // edits pending, as for a read-only file, and they reach it through its plan
                return Optional.of(skipped(
                        job,
                        ports.edits().pending(pr).size()
                                + " pending edit(s) stay pending: the linter does not accept the human pass"
                                + " entry an export writes (" + probe.detail() + ")"));
            }
        }
        return switch (export.run(pr, job)) {
            case PrExport.Attempt.NoPendingEdits none -> Optional.empty();
            case PrExport.Attempt.NoReviewFile none ->
                Optional.of(skipped(
                        job,
                        none.pending() + " pending edit(s) and no review file yet: the review's plan carries them"));
            case PrExport.Attempt.AmbiguousFile ambiguous -> Optional.of(skipped(job, ambiguous.message()));
            case PrExport.Attempt.Ran ran -> Optional.of(afterExport(job, ran.file(), ran.result()));
        };
    }

    private Step skipped(JobId job, String why) {
        ports.events().emit(job, "export-skipped", why);
        return new Step(Optional.of("skipped: " + why), Optional.empty());
    }

    private Step afterExport(JobId job, Path file, ExportResult result) {
        ExportOutcome outcome = PrExport.outcome(file, result);
        ports.events().emit(job, "export-outcome", outcome.describe());
        Optional<String> said = Optional.of(outcome.describe());
        return switch (result) {
            case ExportResult.Exported e -> new Step(said, Optional.empty());
            case ExportResult.NothingPending n -> new Step(said, Optional.empty());
            case ExportResult.ReadOnly r -> new Step(said, Optional.empty());
            case ExportResult.LintFailed f ->
                new Step(
                        said,
                        Optional.of(
                                new Ending(JobStatus.NEEDS_ATTENTION, "EXPORT_" + outcome.code(), outcome.reason())));
            case ExportResult.Conflict c ->
                new Step(
                        said,
                        Optional.of(
                                new Ending(JobStatus.NEEDS_ATTENTION, "EXPORT_" + outcome.code(), outcome.reason())));
            case ExportResult.Refused r ->
                new Step(said, Optional.of(new Ending(JobStatus.FAILED, "EXPORT_REFUSED", outcome.reason())));
        };
    }

    @Override
    public boolean isDeterministic() {
        return review.isDeterministic();
    }

    @Override
    public List<String> stages() {
        return review.stages();
    }

    /** The review cleans up what an earlier attempt left. The export left nothing: it wrote or it didn't. */
    @Override
    public void abandoned(JobId job) {
        review.abandoned(job);
    }
}
