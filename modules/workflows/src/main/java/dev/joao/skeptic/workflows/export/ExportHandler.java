package dev.joao.skeptic.workflows.export;

import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.Actor;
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
import dev.joao.skeptic.workflows.review.ResumableReviews;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@code export} job (DESIGN §5.1, §7.8): writes the PR's pending edits into its review file with the findings
 * module's {@link Exporter}. A deterministic job of one stage, {@value #STAGE}.
 *
 * <p>The queue runs {@code export} and {@code review} jobs of one PR one at a time (the PR writer lock, DESIGN §5.3),
 * so the file a review reads as {@code previous.md} is never half exported. The exporter holds its own per-PR lock
 * and promotes with the byte check, which covers writers outside the queue.
 *
 * <p>Endings: {@code SUCCEEDED} for {@code EXPORTED} and {@code NOTHING_PENDING}. {@code NEEDS_ATTENTION} for
 * {@code READ_ONLY}, {@code LINT_FAILED}, {@code CONFLICT}, {@code AMBIGUOUS_REVIEW_FILE}, {@code REVIEW_RESUMABLE}
 * (the PR has a review that can be resumed, W-3) and {@code LINTER_REJECTS_HUMAN_PASS} (W-1). {@code FAILED} for
 * {@code REFUSED}, {@code NO_REVIEW_FILE}, {@code JOB_NOT_FOUND}, {@code NO_PR}, {@code INVALID_PARAMS} and
 * {@code INTERNAL_ERROR}. Only {@code EXPORTED} changed anything: every other ending leaves the file and the edits as
 * they were. Each ending is also an {@code export-outcome} event.
 */
public final class ExportHandler implements JobHandler {
    /** The only stage, recorded once the export ended on its own. */
    public static final String STAGE = "export";

    /** The reason code of an export the linter probe stopped (W-1). */
    public static final String LINTER_REJECTS_HUMAN_PASS = "LINTER_REJECTS_HUMAN_PASS";

    private static final System.Logger log = System.getLogger(ExportHandler.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * What the handler reads and writes through.
     *
     * @param exporter the app's one exporter, shared with the API
     * @param probe whether the linter accepts a {@code human pass} entry (W-1). Read only for a {@code human pass}
     *     export with pending edits
     * @param resumable the PR's review that can still be resumed, which an export would make conflict (W-3)
     */
    public record Ports(
            JobLookup jobs,
            Exporter exporter,
            PendingEdits edits,
            JobEvents events,
            LinterProbe probe,
            ResumableReviews resumable) {

        /** Ports with no probe (every linter accepts the kind) and no resumable review: tests and earlier wiring. */
        public Ports(JobLookup jobs, Exporter exporter, PendingEdits edits, JobEvents events) {
            this(jobs, exporter, edits, events, LinterProbe.accepting(), ResumableReviews.none());
        }
    }

    private final ExportSettings settings;
    private final Ports ports;
    private final PrExport export;

    public ExportHandler(ExportSettings settings, Ports ports) {
        this.settings = settings;
        this.ports = ports;
        this.export = new PrExport(
                settings.reviewsDir(),
                settings.kind(),
                ports.exporter(),
                ports.edits(),
                ports.events(),
                Actor::exportJob);
    }

    /**
     * Runs the export and ends the job with its outcome: returns on success or a cancel, throws a
     * {@link JobOutcomeException} for {@code NEEDS_ATTENTION} and {@code FAILED}.
     */
    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        ExportOutcome outcome = export(job, params, context);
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
        return List.of(STAGE);
    }

    /**
     * Runs the export and returns how it ended, emitting it as an {@code export-outcome} event.
     *
     * @param params the job's params: empty or {@code {}}, an export takes none
     */
    public ExportOutcome export(JobId job, String params, JobContext context) {
        ExportOutcome outcome = run(job, params, context);
        ports.events().emit(job, "export-outcome", outcome.describe());
        return outcome;
    }

    private ExportOutcome run(JobId job, String params, JobContext context) {
        Optional<Job> row = ports.jobs().find(job);
        if (row.isEmpty()) {
            return ExportOutcome.failed("JOB_NOT_FOUND", "no job " + job);
        }
        if (row.get().prNumber().isEmpty()) {
            return ExportOutcome.failed("NO_PR", "an export job needs a PR number");
        }
        PrNumber pr = PrNumber.of(row.get().prNumber().getAsInt());
        Optional<String> invalid = invalidParams(params);
        if (invalid.isPresent()) {
            return ExportOutcome.failed("INVALID_PARAMS", invalid.get());
        }
        if (context.isStageComplete(STAGE)) {
            // A restart after the export ended and before the queue recorded it: the edits were written or refused
            // then, and are not written twice
            return ExportOutcome.succeeded(
                    "ALREADY_DONE", context.resumeData(STAGE).orElse("the export ended before a restart"));
        }
        if (context.isCancelled()) {
            return new ExportOutcome(JobStatus.CANCELLED, "CANCELLED", "cancelled before the export started");
        }
        Optional<ResumableReviews.Resumable> resumable = ports.resumable().of(pr);
        if (resumable.isPresent()) {
            return ExportOutcome.needsAttention(
                    ResumableReviews.CODE, resumable.get().reason());
        }
        if (settings.kind() == LogEntryKind.HUMAN_PASS
                && !ports.edits().pending(pr).isEmpty()) {
            LinterProbe.HumanPass probe = ports.probe().humanPass(ExportBeforeReview.PROBE_WAIT);
            if (!probe.accepted()) {
                return ExportOutcome.needsAttention(
                        LINTER_REJECTS_HUMAN_PASS,
                        "the linter does not accept the human pass entry an export writes, so nothing was written"
                                + " and the edits stay pending: " + probe.detail());
            }
        }
        ExportOutcome outcome;
        try {
            outcome = PrExport.outcome(export.run(pr, job), pr, settings.reviewsDir());
        } catch (IOException | RuntimeException e) {
            log.log(System.Logger.Level.ERROR, "Export " + job + " failed", e);
            return ExportOutcome.failed("INTERNAL_ERROR", String.valueOf(e.getMessage()));
        }
        if (outcome.status() == JobStatus.SUCCEEDED) {
            context.completeStage(STAGE, Optional.of(outcome.reasonText()));
        }
        return outcome;
    }

    /** Why the params are not empty or {@code {}}, if they aren't. */
    static Optional<String> invalidParams(String params) {
        if (params.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode node = JSON.readTree(params);
            if (node.isObject() && node.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of("an export takes no params, got " + ExportOutcome.cut(params, 200));
        } catch (JacksonException e) {
            return Optional.of("params are not JSON: " + ExportOutcome.cut(params, 200));
        }
    }
}
