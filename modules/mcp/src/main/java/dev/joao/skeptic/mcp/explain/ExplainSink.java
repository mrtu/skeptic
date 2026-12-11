package dev.joao.skeptic.mcp.explain;

import dev.joao.skeptic.core.job.JobId;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Where {@code submit_explanation} keeps an explanation job's submission until its handler seals it (AI-9). The only
 * thing the explain tools write to: nothing here reaches a finding, the review file or the overlay.
 *
 * <p>A second submission of a job replaces the first. Once the job is sealed, a submission is refused, so nothing an
 * agent sends after its job ended is kept.
 */
public interface ExplainSink {
    /**
     * Keeps {@code explanation} as the job's submission, replacing any earlier one.
     *
     * @return false when the job was sealed already: nothing was kept
     */
    boolean submit(ExplainScope scope, Explanation explanation);

    /** The job's last submission, if any, and no more submissions for it from now on. */
    Optional<Explanation> seal(JobId job);

    /** An in-memory sink: an explanation lives as long as its job, which ends with the app. Thread-safe. */
    static ExplainSink inMemory() {
        return new ExplainSink() {
            private final ConcurrentMap<JobId, Optional<Explanation>> submissions = new ConcurrentHashMap<>();
            private final java.util.Set<JobId> sealed = ConcurrentHashMap.newKeySet();

            @Override
            public synchronized boolean submit(ExplainScope scope, Explanation explanation) {
                if (sealed.contains(scope.job())) {
                    return false;
                }
                submissions.put(scope.job(), Optional.of(explanation));
                return true;
            }

            @Override
            public synchronized Optional<Explanation> seal(JobId job) {
                sealed.add(job);
                Optional<Explanation> kept = submissions.remove(job);
                return kept == null ? Optional.empty() : kept;
            }
        };
    }
}
