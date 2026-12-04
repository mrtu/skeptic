package dev.joao.skeptic.core.job;

import java.time.Instant;
import java.util.OptionalLong;

/**
 * One progress event of a job, shown in the UI and streamed over SSE.
 *
 * @param type a short kebab-case kind such as {@code stage-started}, {@code tool-use} or {@code assertion-failed}
 * @param traceOffset byte offset in the job's raw trace file, for AI jobs
 */
public record JobEvent(JobId job, long sequence, Instant at, String type, String summary, OptionalLong traceOffset) {}
