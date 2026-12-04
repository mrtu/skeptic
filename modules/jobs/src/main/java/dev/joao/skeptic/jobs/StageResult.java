package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.job.JobId;
import java.time.Duration;
import java.util.Optional;

/**
 * Result of one stage of a deterministic job (DESIGN §5).
 *
 * @param status SUCCEEDED or FAILED
 * @param payload JSON payload to restore on resume, present when status is SUCCEEDED
 * @param error present when status is FAILED
 */
public record StageResult(
        JobId job,
        String stage,
        String status,
        Optional<String> payload,
        Optional<String> error,
        Optional<Duration> duration) {}
