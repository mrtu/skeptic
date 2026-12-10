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
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * The contract's {@code Job} schema. Absent values are left out, never sent as {@code null}.
 *
 * @param head absent when the job was enqueued without a head (a sync before its first fetch)
 * @param model the model of an AI job, from the job row. Absent for other jobs
 * @param effort the effort of an AI job. Absent for other jobs
 * @param turns agent turns of an AI job's finished calls, as the job row has them. Absent for other jobs
 * @param tokens tokens in and out of an AI job's finished calls. Absent for other jobs
 * @param runMs the job's active run time over its attempts, on the monotonic clock, which stops while the Mac sleeps
 *     (JOB-2). Live while it runs, absent before it first ran
 * @param sleptMs how long the Mac slept while the job ran, over its attempts. Absent before it first ran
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
        Optional<BigDecimal> costUsd,
        Optional<String> model,
        Optional<String> effort,
        OptionalInt turns,
        OptionalLong tokens,
        OptionalLong runMs,
        OptionalLong sleptMs) {

    public static JobJson of(Job job) {
        boolean ai = job.type().isAi();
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
                job.cost(),
                ai ? job.model() : Optional.empty(),
                ai ? job.effort() : Optional.empty(),
                ai ? job.turns() : OptionalInt.empty(),
                ai ? tokens(job) : OptionalLong.empty(),
                job.runMs(),
                job.sleptMs());
    }

    /** Tokens in and out, when the row has either. */
    static OptionalLong tokens(Job job) {
        if (job.tokensIn().isEmpty() && job.tokensOut().isEmpty()) {
            return OptionalLong.empty();
        }
        return OptionalLong.of((long) job.tokensIn().orElse(0) + job.tokensOut().orElse(0));
    }

    /** The queue stores an empty head for a job enqueued without one. */
    static Optional<String> head(Job job) {
        return job.headSha().filter(h -> !h.isEmpty());
    }

    static String priority(JobPriority priority) {
        return priority.name().toLowerCase(Locale.ROOT);
    }

    /**
     * The contract's {@code JobEvent} schema.
     *
     * @param detail the event's structured detail, a {@code TraceStep} on an agent's steps (UX §4). Its strings are
     *     sent as they are stored: cleaned and cut, never HTML-escaped, for the client to render as text
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record Event(
            String job,
            long sequence,
            Instant at,
            String type,
            String summary,
            OptionalLong traceOffset,
            Optional<Map<String, Object>> detail) {
        public static Event of(JobEvent event) {
            return new Event(
                    event.job().value(),
                    event.sequence(),
                    event.at(),
                    event.type(),
                    event.summary(),
                    event.traceOffset(),
                    event.detail());
        }
    }
}
