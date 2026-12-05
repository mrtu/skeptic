package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import java.util.List;
import java.util.function.Consumer;

/** {@link JobEvents} that can also be read back and followed, for SSE (DESIGN §5, §13). */
public interface JobEventStream extends JobEvents {

    /** The job's stored events with a sequence above {@code afterSequence}, in order. 0 returns all. */
    List<JobEvent> after(JobId job, long afterSequence);

    /**
     * Calls the listener for every event emitted from now on, for any job, on the emitting thread. A listener that
     * throws is logged and skipped, it never fails the emit. Close the subscription to stop.
     */
    Subscription subscribe(Consumer<JobEvent> listener);

    /** An active subscription. */
    interface Subscription extends AutoCloseable {
        @Override
        void close();
    }
}
