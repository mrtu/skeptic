package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import java.time.Clock;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;

/** Keeps every emitted event in memory, numbered per job from 1. */
public final class RecordingJobEvents implements JobEvents {
    private final Clock clock;
    private final List<JobEvent> events = new CopyOnWriteArrayList<>();

    public RecordingJobEvents(Clock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized JobEvent emit(JobId job, String type, String summary, OptionalLong traceOffset) {
        long sequence = events.stream().filter(e -> e.job().equals(job)).count() + 1;
        JobEvent event = new JobEvent(job, sequence, clock.instant(), type, summary, traceOffset);
        events.add(event);
        return event;
    }

    public List<JobEvent> events() {
        return List.copyOf(events);
    }

    public List<String> types(JobId job) {
        return events.stream()
                .filter(e -> e.job().equals(job))
                .map(JobEvent::type)
                .toList();
    }
}
