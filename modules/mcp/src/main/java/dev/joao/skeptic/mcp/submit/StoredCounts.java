package dev.joao.skeptic.mcp.submit;

import dev.joao.skeptic.core.job.JobId;

/**
 * How many hints and findings a review job has already stored, as the store holds them. The submission tools cap
 * both per job, and start each job's count from here, so a restart followed by a resume does not give the job a
 * fresh allowance (wave 3 review, F3-5).
 *
 * <p>The store is the {@code findings} module's, behind {@code SubmissionSink}, which has no count yet. Until it has,
 * the app passes {@link #NONE} and the caps hold within one process only.
 */
public interface StoredCounts {
    /** Nothing stored: each job's counts start at zero in this process. */
    StoredCounts NONE = new StoredCounts() {
        @Override
        public int hints(JobId job) {
            return 0;
        }

        @Override
        public int findings(JobId job) {
            return 0;
        }
    };

    /** Hints the job has stored. */
    int hints(JobId job);

    /** Distinct findings the job has stored. A resubmitted id counts once. */
    int findings(JobId job);
}
