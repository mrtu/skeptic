package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.job.JobId;

/**
 * Validates and stores what the agent submits during a review (DESIGN §8.2). Validation failures are
 * returned, not thrown. Resubmitting a finding id replaces the earlier submission in the same job.
 *
 * <p>A submission never changes a finding that a review already merged: it is recorded for its job
 * ({@link FindingQuery#submissions}) and applied by the merge after the review file is promoted. Only an id the PR has
 * no finding for, or one that is still a live draft no merge has touched, shows at once as a {@code DRAFT}.
 *
 * <p>Caps per job, counted in the store so a restart doesn't reset them: {@link #MAX_FINDINGS_PER_JOB} finding ids
 * and {@link #MAX_HINTS_PER_JOB} hints. Past the cap a submission is rejected.
 *
 * <p>Implementation: {@code findings}. Fake: {@code InMemoryFindings}. Contract: {@code SubmissionSinkContract}.
 */
public interface SubmissionSink {
    /** The most distinct finding ids one job may submit. Resubmitting an id the job already submitted is not counted. */
    int MAX_FINDINGS_PER_JOB = 200;

    /** The most hints one job may submit. */
    int MAX_HINTS_PER_JOB = 100;

    /**
     * Checks: the id belongs to the scope's PR, exactly one primary anchor, every anchor's lines exist at
     * its commit with matching quoted text, and the primary anchor touches the diff unless the finding is
     * pre-existing.
     */
    SubmissionResult submitFinding(ReviewScope scope, FindingSubmission submission);

    /** Checks: the id is in {@code previous.md} and the rationale is not blank. */
    SubmissionResult submitDisposition(ReviewScope scope, DispositionSubmission submission);

    /** Checks: text is not blank and at most {@link HintSubmission#MAX_TEXT} characters, and the anchor is valid. */
    SubmissionResult submitHint(ReviewScope scope, HintSubmission submission);

    /**
     * Removes the live drafts {@code job}'s submissions show, for a job that ends without promoting a review file
     * (F9-1): a draft is a finding only the sink wrote ({@code SUBMISSION}, {@code DRAFT}), which no merge took. A
     * finding a review merged is left alone, and so are the job's recorded submissions, so a merge of its file later
     * (a re-merge at start) still has them. A draft another job also submitted and has not discarded stays, as that
     * job may still resume: the last of them to discard removes it (F11-2). A job that submits again after its
     * discard holds its drafts again. A draft with a pending edit (accepted, retitled, reweighted) is the user's and
     * stays whatever discards it (F16-1): another job's submission of its id gets a finding of its own, and the kept
     * draft gives up the id (N19-1). Once its last pending edit is undone with every job that submitted it discarded,
     * the draft goes (N19-2).
     *
     * @return how many findings were removed
     */
    int discardDrafts(JobId job);
}
