package dev.joao.skeptic.app.api.jobs;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * The contract's {@code Job} schema. Absent values are left out, never sent as {@code null}.
 *
 * @param head absent when the job was enqueued without a head (a sync before its first fetch)
 */
@JsonInclude(JsonInclude.Include.NON_ABSENT)
public record JobJson(
        String id,
        JobType type,
        OptionalInt pr,
        Optional<String> head,
        JobStatus status,
        String priority,
        int attempt,
        Instant createdAt,
        Optional<Instant> startedAt,
        Optional<Instant> finishedAt,
        Optional<String> error,
        Optional<BigDecimal> costUsd) {

    public static JobJson of(Job job) {
        return new JobJson(
                job.id().value(),
                job.type(),
                job.prNumber(),
                head(job),
                job.status(),
                priority(job.priority()),
                job.attempt(),
                job.created(),
                job.started(),
                job.finished(),
                job.error(),
                job.cost());
    }

    /** The queue stores an empty head for a job enqueued without one. */
    static Optional<String> head(Job job) {
        return job.headSha().filter(h -> !h.isEmpty());
    }

    static String priority(JobPriority priority) {
        return priority.name().toLowerCase(Locale.ROOT);
    }

    /** The contract's {@code JobEvent} schema. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record Event(String job, long sequence, Instant at, String type, String summary, OptionalLong traceOffset) {
        public static Event of(JobEvent event) {
            return new Event(
                    event.job().value(),
                    event.sequence(),
                    event.at(),
                    event.type(),
                    event.summary(),
                    event.traceOffset());
        }
    }
}
