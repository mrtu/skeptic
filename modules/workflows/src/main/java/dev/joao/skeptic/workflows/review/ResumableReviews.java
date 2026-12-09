package dev.joao.skeptic.workflows.review;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.jobs.Job;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Whether a PR has a review that can still be resumed (wave M2b review, W-3). A resumed session has read its
 * {@code previous.md} already, so an export between the stop and the resume makes the resume end
 * {@code PROMOTION_CONFLICT} after it spent the rest of the budget. The {@code export} job and the export API refuse
 * while this answers a run, with {@link #CODE}.
 *
 * <p>Resumable means: the PR's newest review run ended {@code BUDGET_EXCEEDED} or {@code INTERRUPTED}, its job has
 * that status still (or is queued or running again for its resume), and its run directory exists (the cleanup deletes
 * it after 30 days, and a resume then fails). A newer review of the PR supersedes it: that review exports the edits
 * itself, and the old session's promotion would conflict with its file anyway. So the way past the refusal is to
 * resume the review, or to start a new one.
 */
public final class ResumableReviews {
    /** The reason code of a refused export. */
    public static final String CODE = "REVIEW_RESUMABLE";

    private static final String SUPERSEDED = "PROMOTED_FILE_CHANGED";

    private static final Set<JobStatus> STOPPED = Set.of(JobStatus.BUDGET_EXCEEDED, JobStatus.INTERRUPTED);
    private static final Set<JobStatus> RESUMABLE_JOB =
            Set.of(JobStatus.BUDGET_EXCEEDED, JobStatus.INTERRUPTED, JobStatus.QUEUED, JobStatus.RUNNING);

    /** A review the PR can still resume. */
    public record Resumable(JobId job, JobStatus status) {
        /** For the user: why an export is refused now. */
        public String reason() {
            return "review " + job.value() + " of this PR stopped " + status
                    + " and can be resumed. Its session read the review file before the edits, so an export now would"
                    + " make the resume end PROMOTION_CONFLICT. Resume that review, start a new one, which"
                    + " exports the edits first, or dismiss it, so it can no longer be resumed";
        }
    }

    private final Function<PrNumber, Optional<ReviewRuns.ReviewRun>> latest;
    private final JobLookup jobs;

    private ResumableReviews(Function<PrNumber, Optional<ReviewRuns.ReviewRun>> latest, JobLookup jobs) {
        this.latest = latest;
        this.jobs = jobs;
    }

    /** Over the review runs ({@link ReviewRuns#latest}) and the job rows. */
    public static ResumableReviews of(ReviewRuns runs, JobLookup jobs) {
        return new ResumableReviews(runs::latest, jobs);
    }

    /** No PR ever has a resumable review: for a caller with no review runs. */
    public static ResumableReviews none() {
        return new ResumableReviews(pr -> Optional.empty(), id -> Optional.empty());
    }

    /** The PR's resumable review, if it has one. */
    public Optional<Resumable> of(PrNumber pr) {
        // A run whose promoted file was superseded would conflict on resume: never resumable (wave M2c review)
        Optional<ReviewRuns.ReviewRun> run = latest.apply(pr)
                .filter(r -> STOPPED.contains(r.status()))
                .filter(r -> !r.reasonCode().equals(Optional.of(SUPERSEDED)));
        if (run.isEmpty()) {
            return Optional.empty();
        }
        Optional<JobStatus> job = jobs.find(run.get().job()).map(Job::status);
        if (job.isEmpty()
                || !RESUMABLE_JOB.contains(job.get())
                || !Files.isDirectory(run.get().runDirectory(), LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        return Optional.of(new Resumable(run.get().job(), run.get().status()));
    }
}
