package dev.joao.skeptic.core.finding;

/**
 * Validates and stores what the agent submits during a review (DESIGN §8.2). Validation failures are
 * returned, not thrown. Resubmitting a finding id replaces the earlier submission in the same job.
 *
 * <p>Implementation: {@code findings}. Fake: {@code InMemoryFindings}. Contract: {@code SubmissionSinkContract}.
 */
public interface SubmissionSink {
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
}
