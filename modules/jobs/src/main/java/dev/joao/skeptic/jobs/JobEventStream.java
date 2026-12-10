package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** {@link JobEvents} that can also be read back and followed, for SSE (DESIGN §5, §13). */
public interface JobEventStream extends JobEvents {

    /** The job's stored events with a sequence above {@code afterSequence}, in order. 0 returns all. */
    List<JobEvent> after(JobId job, long afterSequence);

    /** The job's last {@code limit} stored events, in order. */
    List<JobEvent> latest(JobId job, int limit);

    /**
     * Deletes the stored events of jobs that ended before {@code endedBefore}, except those of the {@code keep} types,
     * and returns how many went. A job still queued or running keeps all of its events. This default prunes nothing.
     */
    default int prune(java.time.Instant endedBefore, Set<String> keep) {
        return 0;
    }

    /**
     * The job's last {@code limit} stored events of the given types, in order, however many events of other types
     * it has. This default reads every event, a store does better.
     */
    default List<JobEvent> ofTypes(JobId job, Set<String> types, int limit) {
        if (limit < 1 || types.isEmpty()) {
            return List.of();
        }
        List<JobEvent> matching =
                after(job, 0).stream().filter(e -> types.contains(e.type())).toList();
        return matching.subList(Math.max(0, matching.size() - limit), matching.size());
    }

    /**
     * The stored events of the given types of each job, in order, for many jobs in one read. A job with none is left
     * out. This default reads every event of each job, a store does better.
     */
    default Map<JobId, List<JobEvent>> ofTypes(Collection<JobId> jobs, Set<String> types) {
        Map<JobId, List<JobEvent>> found = new LinkedHashMap<>();
        for (JobId job : jobs) {
            List<JobEvent> matching = types.isEmpty()
                    ? List.of()
                    : after(job, 0).stream()
                            .filter(e -> types.contains(e.type()))
                            .toList();
            if (!matching.isEmpty()) {
                found.put(job, matching);
            }
        }
        return found;
    }

    /**
     * Calls the listener for every event emitted from now on, for any job, on the emitting thread, once the event is
     * committed: an event emitted inside a transaction reaches listeners after the commit, and never on a rollback.
     * A listener that throws is logged and skipped, it never fails the emit. Close the subscription to stop.
     */
    Subscription subscribe(Consumer<JobEvent> listener);

    /** An active subscription. */
    interface Subscription extends AutoCloseable {
        @Override
        void close();
    }
}
