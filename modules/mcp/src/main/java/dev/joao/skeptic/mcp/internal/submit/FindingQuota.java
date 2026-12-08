package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingFileId;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Caps the distinct findings one review job may store (wave 3 review, F3-5). Resubmitting an id replaces the stored
 * finding, so it never counts twice. A job's ids start from those already stored, given by {@code stored}, the first
 * time this process sees the job, so a restart does not reset the count, and an id stored before it is a replacement
 * after it (F7-4). Counts are kept for the most recent
 * {@link #JOBS} jobs only. A job forgotten and seen again starts from {@code stored} again.
 */
public final class FindingQuota {
    /** Findings one job may store by default. A review file with more is not one a person reads. */
    public static final int DEFAULT_MAX_PER_JOB = 200;

    static final int JOBS = 256;

    /** Whether a submission may go to the sink. */
    enum Admission {
        /** An id this job has not stored here: it takes a slot. */
        NEW,
        /** An id this job already stored here: a replacement, which takes none. */
        KNOWN,
        /** A new id, but the job has no slot left. */
        FULL
    }

    private final int maxPerJob;
    private final Function<JobId, Set<FindingFileId>> stored;
    private final Map<JobId, Set<FindingFileId>> counts = new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<JobId, Set<FindingFileId>> eldest) {
            return size() > JOBS;
        }
    };

    public FindingQuota(int maxPerJob, Function<JobId, Set<FindingFileId>> stored) {
        if (maxPerJob < 1) {
            throw new IllegalArgumentException("maxPerJob must be at least 1");
        }
        this.maxPerJob = maxPerJob;
        this.stored = stored;
    }

    int max() {
        return maxPerJob;
    }

    synchronized Admission admit(JobId job, FindingFileId id) {
        Set<FindingFileId> ids = counts.computeIfAbsent(job, j -> new HashSet<>(stored.apply(j)));
        if (ids.contains(id)) {
            return Admission.KNOWN;
        }
        if (ids.size() >= maxPerJob) {
            return Admission.FULL;
        }
        ids.add(id);
        return Admission.NEW;
    }

    /** Gives back the slot of a new id the sink did not store. */
    synchronized void forget(JobId job, FindingFileId id) {
        Set<FindingFileId> ids = counts.get(job);
        if (ids != null) {
            ids.remove(id);
        }
    }
}
