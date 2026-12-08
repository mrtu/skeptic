package dev.joao.skeptic.mcp.submit;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingFileId;
import java.util.Set;

/**
 * How many hints and findings a review job has already stored, as the store holds them. The submission tools cap
 * both per job, and start each job's count from here, so a restart followed by a resume does not give the job a
 * fresh allowance (wave 3 review, F3-5).
 *
 * <p>The app passes {@link #NONE}: the {@code findings} store counts both per job in the database and refuses past
 * {@code SubmissionSink.MAX_FINDINGS_PER_JOB}, which is the cap that survives a restart. Findings are given as the ids
 * stored, not a count, so an id the job stored before a restart and submits again replaces it and takes no slot
 * (F7-4).
 */
public interface StoredCounts {
    /** Nothing stored: each job's counts start at zero in this process. */
    StoredCounts NONE = new StoredCounts() {
        @Override
        public int hints(JobId job) {
            return 0;
        }

        @Override
        public Set<FindingFileId> findings(JobId job) {
            return Set.of();
        }
    };

    /** Hints the job has stored. */
    int hints(JobId job);

    /** The distinct finding ids the job has stored. */
    Set<FindingFileId> findings(JobId job);
}
