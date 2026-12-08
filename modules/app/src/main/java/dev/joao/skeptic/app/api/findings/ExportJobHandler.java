package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.export.ExportRequest;
import dev.joao.skeptic.findings.export.ExportResult;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobOutcome;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.jobs.JobQueue;
import java.util.List;
import java.util.function.Supplier;

/**
 * Runs an EXPORT job: the PR's pending edits written into its review file as a {@code human pass} (DESIGN §7.8). Only
 * {@link ExportResult.Exported} succeeds. Every other result wrote nothing and ends the job FAILED with the reason, so
 * the edits stay pending. Deterministic: an export that runs again after a restart finds what is still pending.
 */
final class ExportJobHandler implements JobHandler {

    /** The longest list of reasons put into a job's error. */
    static final int MAX_REASONS = 20;

    private final Exporter exporter;
    private final WorkspaceReviewFiles reviewFiles;
    private final Supplier<JobQueue> queue;

    ExportJobHandler(Exporter exporter, WorkspaceReviewFiles reviewFiles, Supplier<JobQueue> queue) {
        this.exporter = exporter;
        this.reviewFiles = reviewFiles;
        this.queue = queue;
    }

    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        Job row = queue.get().findById(job).orElseThrow(() -> new IllegalStateException("no job " + job));
        if (row.prNumber().isEmpty()) {
            throw failed("An export needs a PR");
        }
        PrNumber pr = PrNumber.of(row.prNumber().getAsInt());
        WorkspaceReviewFiles.Read file =
                reviewFiles.find(pr).orElseThrow(() -> failed("PR " + pr.value() + " has no review file"));
        ExportResult result = exporter.export(ExportRequest.humanPass(pr, file.path(), job));
        context.outcomeReached();
        if (!(result instanceof ExportResult.Exported)) {
            throw failed(reason(result));
        }
    }

    /** What the user reads when an export wrote nothing. Lint text quotes the file and is shown as text. */
    static String reason(ExportResult result) {
        return switch (result) {
            case ExportResult.Exported exported ->
                "Exported " + exported.edits().size() + " edits";
            case ExportResult.NothingPending nothing ->
                nothing.waiting() == 0
                        ? "Nothing to export"
                        : "Nothing to export: " + nothing.waiting() + " edits wait for a draft to be accepted";
            case ExportResult.ReadOnly readOnly ->
                "The review file fails the linter, so it is read-only: "
                        + join(readOnly.errors().stream()
                                .map(ReviewFileLint::line)
                                .toList());
            case ExportResult.LintFailed failed ->
                "The exported file failed the linter, nothing was written: "
                        + join(failed.errors().stream()
                                .map(ReviewFileLint::line)
                                .toList());
            case ExportResult.Conflict conflict ->
                "The review file changed on disk during the export, nothing was written";
            case ExportResult.Refused refused -> "The export was refused: " + join(refused.reasons());
        };
    }

    private static String join(List<String> reasons) {
        return String.join("; ", reasons.stream().limit(MAX_REASONS).toList());
    }

    private static JobOutcomeException failed(String reason) {
        return new JobOutcomeException(JobOutcome.failed(reason));
    }

    @Override
    public boolean isDeterministic() {
        return true;
    }
}
