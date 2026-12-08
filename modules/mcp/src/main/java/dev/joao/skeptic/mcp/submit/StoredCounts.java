package dev.joao.skeptic.mcp.submit;

import dev.joao.skeptic.core.job.JobId;

/**
 * How many hints and findings a review job has already stored, as the store holds them. The submission tools cap
 * both per job, and start each job's count from here, so a restart followed by a resume does not give the job a
 * fresh allowance (wave 3 review, F3-5).
 *
 * <p>The app passes {@link #NONE}: the {@code findings} store counts both per job in the database and refuses past
 * {@code SubmissionSink.MAX_FINDINGS_PER_JOB}, which is the cap that survives a restart. Don't pass a real count: the
 * finding quota would count an id the job stored before the restart and submits again as a new one (F7-4).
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
