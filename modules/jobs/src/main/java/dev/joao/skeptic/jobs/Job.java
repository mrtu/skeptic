package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * A job in the queue or completed. Immutable snapshot of the row (DESIGN §12).
 *
 * @param params JSON parameters, type-specific
 * @param cost cost in USD, present when finished
 * @param error present when status is FAILED, ABORTED or NEEDS_ATTENTION
 * @param runMs active run time in milliseconds over every attempt, measured on the monotonic clock, which stops while
 *     the Mac sleeps (JOB-2): live while the job runs, empty before it first ran
 * @param sleptMs how long the Mac slept while the job ran, over every attempt: live while it runs, empty before it
 *     first ran
 */
public record Job(
        JobId id,
        JobType type,
        OptionalInt prNumber,
        Optional<String> headSha,
        String params,
        String paramsHash,
        JobStatus status,
        JobPriority priority,
        int attempt,
        Optional<String> sessionId,
        Optional<String> model,
        Optional<String> effort,
        Optional<String> cliVersion,
        Optional<String> skillHash,
        Optional<BigDecimal> cost,
        OptionalInt tokensIn,
        OptionalInt tokensOut,
        OptionalInt turns,
        Instant created,
        Optional<Instant> started,
        Optional<Instant> finished,
        Optional<String> error,
        OptionalLong runMs,
        OptionalLong sleptMs) {

    /** A job without run time, as before JOB-2. */
    public Job(
            JobId id,
            JobType type,
            OptionalInt prNumber,
            Optional<String> headSha,
            String params,
            String paramsHash,
            JobStatus status,
            JobPriority priority,
            int attempt,
            Optional<String> sessionId,
            Optional<String> model,
            Optional<String> effort,
            Optional<String> cliVersion,
            Optional<String> skillHash,
            Optional<BigDecimal> cost,
            OptionalInt tokensIn,
            OptionalInt tokensOut,
            OptionalInt turns,
            Instant created,
            Optional<Instant> started,
            Optional<Instant> finished,
            Optional<String> error) {
        this(
                id,
                type,
                prNumber,
                headSha,
                params,
                paramsHash,
                status,
                priority,
                attempt,
                sessionId,
                model,
                effort,
                cliVersion,
                skillHash,
                cost,
                tokensIn,
                tokensOut,
                turns,
                created,
                started,
                finished,
                error,
                OptionalLong.empty(),
                OptionalLong.empty());
    }
}
