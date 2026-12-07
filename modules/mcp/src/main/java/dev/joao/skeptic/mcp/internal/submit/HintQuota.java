package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.job.JobId;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Caps the hints one review job may store (wave 2b review, MCP-2 M4). Counts are kept for the most recent
 * {@link #JOBS} jobs only, which is more than ever run at once.
 */
public final class HintQuota {
    /** Hints one job may store by default. */
    public static final int DEFAULT_MAX_PER_JOB = 100;

    static final int JOBS = 256;

    private final int maxPerJob;
    private final Map<JobId, Integer> counts = new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<JobId, Integer> eldest) {
            return size() > JOBS;
        }
    };

    public HintQuota() {
        this(DEFAULT_MAX_PER_JOB);
    }

    public HintQuota(int maxPerJob) {
        if (maxPerJob < 1) {
            throw new IllegalArgumentException("maxPerJob must be at least 1");
        }
        this.maxPerJob = maxPerJob;
    }

    int max() {
        return maxPerJob;
    }

    /** Takes one slot for the job. False when the job has used them all. */
    synchronized boolean take(JobId job) {
        int used = counts.getOrDefault(job, 0);
        if (used >= maxPerJob) {
            return false;
        }
        counts.put(job, used + 1);
        return true;
    }

    /** Gives back a slot taken for a hint the sink did not store. */
    synchronized void giveBack(JobId job) {
        int used = counts.getOrDefault(job, 0);
        if (used > 1) {
            counts.put(job, used - 1);
        } else {
            counts.remove(job);
        }
    }
}
