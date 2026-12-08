package dev.joao.skeptic.workflows.export;

import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.PendingEdits;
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
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * The review job with the export of DESIGN §7.8 step 2 in front: when a review starts for a PR with pending edits, the
 * edits are written into the review file first, so the agent reads the user's decisions in {@code previous.md}.
 *
 * <p>It wraps the review's {@link JobHandler} and exports inside the review job, before the review's own prepare
 * stage. The queue has given the job the PR writer lock (DESIGN §5.3) for its whole run, so no other review or export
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
        this.export =
                new PrExport(settings.reviewsDir(), settings.kind(), ports.exporter(), ports.edits(), ports.events());
    }

    /** The handler this one runs after its export. */
    public JobHandler review() {
        return review;
    }

    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        exportFirst(job, context);
        review.handle(job, params, context);
    }

    private void exportFirst(JobId job, JobContext context) throws IOException, JobOutcomeException {
        if (context.isCancelled() || ports.runs().find(job).isPresent()) {
            return;
        }
        Optional<PrNumber> pr = ports.jobs()
                .find(job)
                .map(Job::prNumber)
                .filter(n -> n.isPresent())
                .map(n -> PrNumber.of(n.getAsInt()));
        if (pr.isEmpty()) {
            // The review reports a missing job or PR itself
            return;
        }
        if (kind == LogEntryKind.HUMAN_PASS && !ports.edits().pending(pr.get()).isEmpty()) {
            LinterProbe.HumanPass probe = ports.probe().humanPass();
            if (!probe.accepted()) {
                // W-1: the export would fail the lint and stop every review of the PR. The review runs with the
                // edits pending, as for a read-only file, and they reach it through its plan
                ports.events()
                        .emit(
                                job,
                                "export-skipped",
                                ports.edits().pending(pr.get()).size()
                                        + " pending edit(s) stay pending: the linter does not accept the human pass"
                                        + " entry an export writes (" + probe.detail() + ")");
                return;
            }
        }
        switch (export.run(pr.get(), job)) {
            case PrExport.Attempt.NoPendingEdits none -> {}
            case PrExport.Attempt.NoReviewFile none ->
                ports.events()
                        .emit(
                                job,
                                "export-skipped",
                                none.pending()
                                        + " pending edit(s) and no review file yet: the review's plan carries them");
            case PrExport.Attempt.AmbiguousFile ambiguous ->
                ports.events().emit(job, "export-skipped", ambiguous.message());
            case PrExport.Attempt.Ran ran -> afterExport(job, ran.file(), ran.result());
        }
    }

    private void afterExport(JobId job, Path file, ExportResult result) throws JobOutcomeException {
        ExportOutcome outcome = PrExport.outcome(file, result);
        ports.events().emit(job, "export-outcome", outcome.describe());
        switch (result) {
            case ExportResult.Exported e -> {}
            case ExportResult.NothingPending n -> {}
            case ExportResult.ReadOnly r -> {}
            case ExportResult.LintFailed f ->
                throw new JobOutcomeException(
                        JobOutcome.needsAttention("EXPORT_" + outcome.code() + ": " + outcome.reason()));
            case ExportResult.Conflict c ->
                throw new JobOutcomeException(
                        JobOutcome.needsAttention("EXPORT_" + outcome.code() + ": " + outcome.reason()));
            case ExportResult.Refused r ->
                throw new JobOutcomeException(JobOutcome.failed("EXPORT_REFUSED: " + outcome.reason()));
        }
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
