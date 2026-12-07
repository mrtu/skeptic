package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.job.JobId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * Caps the hints one review job may store (wave 2b review, MCP-2 M4). Only stored hints count: a slot taken for a
 * hint the sink rejects is given back. A job's count starts from what is already stored, given by {@code stored},
 * the first time this process sees the job, so a restart followed by a resume does not give the job a fresh
 * allowance (wave 3 review, F3-5). Counts are kept for the most recent {@link #JOBS} jobs only, which is more than
 * ever run at once, and a job forgotten and seen again starts from {@code stored} again.
 */
public final class HintQuota {
    /** Hints one job may store by default. */
    public static final int DEFAULT_MAX_PER_JOB = 100;

    static final int JOBS = 256;

    private final int maxPerJob;
    private final ToIntFunction<JobId> stored;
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
        this(maxPerJob, job -> 0);
    }

    public HintQuota(int maxPerJob, ToIntFunction<JobId> stored) {
        if (maxPerJob < 1) {
            throw new IllegalArgumentException("maxPerJob must be at least 1");
        }
        this.maxPerJob = maxPerJob;
        this.stored = stored;
    }

    int max() {
        return maxPerJob;
    }

    /** Takes one slot for the job. False when the job has used them all. */
    synchronized boolean take(JobId job) {
        Integer known = counts.get(job);
        int used = known != null ? known : stored.applyAsInt(job);
        if (used >= maxPerJob) {
            counts.put(job, used);
            return false;
        }
        counts.put(job, used + 1);
        return true;
    }

    /** Gives back a slot taken for a hint the sink did not store. */
    synchronized void giveBack(JobId job) {
        Integer used = counts.get(job);
        if (used != null && used > 0) {
            counts.put(job, used - 1);
        }
    }
}
