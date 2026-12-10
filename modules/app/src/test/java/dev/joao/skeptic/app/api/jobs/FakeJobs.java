package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Enqueued;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.StageResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A job queue and an event stream whose state a test sets directly, so it can show a reader any interleaving: a
 * status without its event, an event without its status, or a submit that found an existing job.
 */
final class FakeJobs {
    static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

    final Map<JobId, Job> jobs = new ConcurrentHashMap<>();
    final List<JobEvent> stored = new CopyOnWriteArrayList<>();
    private final List<Consumer<JobEvent>> listeners = new CopyOnWriteArrayList<>();
    /** What {@link Queue#submit} answers. */
    Function<EnqueueRequest, Enqueued> submit = r -> {
        throw new UnsupportedOperationException();
    };

    /** What {@link Queue#dismiss} answers (F13-5). */
    java.util.function.BiPredicate<JobId, String> dismiss = (id, reason) -> false;

    /** What {@link Queue#settle} answers. */
    java.util.function.BiPredicate<JobId, dev.joao.skeptic.core.job.JobStatus> settle = (id, to) -> false;

    final Queue queue = new Queue();
    final Events events = new Events();

    static Job job(String id, JobType type, int pr, JobStatus status) {
        return new Job(
                JobId.of(id),
                type,
                OptionalInt.of(pr),
                Optional.of("a".repeat(40)),
                "{}",
                "hash",
                status,
                JobPriority.USER,
                1,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                OptionalInt.empty(),
                OptionalInt.empty(),
                OptionalInt.empty(),
                T0,
                Optional.empty(),
                Optional.empty(),
                Optional.empty());
    }

    Job put(Job job) {
        jobs.put(job.id(), job);
        return job;
    }

    void status(JobId id, JobStatus status) {
        Job j = jobs.get(id);
        jobs.put(id, job(id.value(), j.type(), j.prNumber().orElseThrow(), status));
    }

    /** Stores an event without telling listeners. */
    JobEvent store(JobId job, String type) {
        return store(job, type, type);
    }

    /** Stores an event with its summary without telling listeners. */
    JobEvent store(JobId job, String type, String summary) {
        return store(job, type, summary, Optional.empty());
    }

    /** Stores an event with its summary and detail without telling listeners. */
    JobEvent store(JobId job, String type, String summary, Optional<Map<String, Object>> detail) {
        long sequence = stored.stream()
                        .filter(e -> e.job().equals(job))
                        .mapToLong(JobEvent::sequence)
                        .max()
                        .orElse(0)
                + 1;
        JobEvent event = new JobEvent(job, sequence, T0, type, summary, OptionalLong.empty(), detail);
        stored.add(event);
        return event;
    }

    /** Tells listeners about an event, as a commit would. */
    void notifyListeners(JobEvent event) {
        listeners.forEach(l -> l.accept(event));
    }

    final class Queue implements JobQueue {
        @Override
        public Enqueued submit(EnqueueRequest request) {
            return FakeJobs.this.submit.apply(request);
        }

        @Override
        public Optional<Job> findById(JobId id) {
            return Optional.ofNullable(jobs.get(id));
        }

        @Override
        public List<Job> list(JobFilter filter) {
            return matching(filter).toList();
        }

        @Override
        public List<Job> latest(JobFilter filter, int limit) {
            return matching(filter)
                    .sorted(Comparator.comparing((Job j) -> j.id().value()).reversed())
                    .limit(limit)
                    .toList();
        }

        private java.util.stream.Stream<Job> matching(JobFilter filter) {
            return jobs.values().stream()
                    .filter(j -> filter.prNumber().isEmpty() || j.prNumber().equals(filter.prNumber()))
                    .filter(j -> filter.status().isEmpty() || filter.status().get() == j.status());
        }

        @Override
        public boolean cancel(JobId id) {
            return false;
        }

        @Override
        public boolean resume(JobId id) {
            return false;
        }

        @Override
        public boolean dismiss(JobId id, String reason) {
            return FakeJobs.this.dismiss.test(id, reason);
        }

        @Override
        public boolean settle(JobId id, dev.joao.skeptic.core.job.JobStatus to, String reason) {
            return FakeJobs.this.settle.test(id, to);
        }

        @Override
        public List<StageResult> stages(JobId id) {
            return List.of();
        }

        @Override
        public void registerHandler(JobType type, JobHandler handler) {}

        @Override
        public void start() {}

        @Override
        public void close() {}
    }

    final class Events implements JobEventStream {
        @Override
        public JobEvent emit(JobId job, String type, String summary, OptionalLong traceOffset) {
            JobEvent event = store(job, type, summary);
            notifyListeners(event);
            return event;
        }

        @Override
        public JobEvent emit(
                JobId job,
                String type,
                String summary,
                Optional<Map<String, Object>> detail,
                OptionalLong traceOffset) {
            JobEvent event = store(job, type, summary, detail);
            notifyListeners(event);
            return event;
        }

        @Override
        public List<JobEvent> after(JobId job, long afterSequence) {
            List<JobEvent> out = new ArrayList<>();
            for (JobEvent e : stored) {
                if (e.job().equals(job) && e.sequence() > afterSequence) {
                    out.add(e);
                }
            }
            out.sort(Comparator.comparingLong(JobEvent::sequence));
            return out;
        }

        @Override
        public List<JobEvent> latest(JobId job, int limit) {
            List<JobEvent> all = after(job, 0);
            return all.subList(Math.max(0, all.size() - limit), all.size());
        }

        @Override
        public Subscription subscribe(Consumer<JobEvent> listener) {
            listeners.add(listener);
            return () -> listeners.remove(listener);
        }
    }
}
