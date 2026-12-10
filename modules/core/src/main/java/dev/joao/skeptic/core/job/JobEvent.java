package dev.joao.skeptic.core.job;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * One progress event of a job, shown in the UI and streamed over SSE.
 *
 * @param type a short kebab-case kind such as {@code stage-started}, {@code tool-use} or {@code assertion-failed}
 * @param traceOffset byte offset in the job's raw trace file, for AI jobs
 * @param detail a small structured payload sent as a JSON object beside the summary, such as the contract's
 *     {@code TraceStep} on an agent's {@code tool-use} event. Flat: string keys, and values that are strings, whole
 *     numbers ({@code Long}), decimals ({@code Double}) or booleans. Kept in insertion order and unmodifiable
 */
public record JobEvent(
        JobId job,
        long sequence,
        Instant at,
        String type,
        String summary,
        OptionalLong traceOffset,
        Optional<Map<String, Object>> detail) {

    public JobEvent {
        detail = detail.map(JobEvent::checkedDetail);
    }

    /** An event with no detail. */
    public JobEvent(JobId job, long sequence, Instant at, String type, String summary, OptionalLong traceOffset) {
        this(job, sequence, at, type, summary, traceOffset, Optional.empty());
    }

    /**
     * A detail map as {@link #detail} holds it: an unmodifiable copy in the same order, {@code Integer},
     * {@code Short} and {@code Byte} widened to {@code Long} and {@code Float} to {@code Double}, so a detail read
     * back from JSON equals the one emitted.
     *
     * @throws IllegalArgumentException for an empty key or a value of another type
     */
    public static Map<String, Object> checkedDetail(Map<String, Object> detail) {
        Map<String, Object> copy = new LinkedHashMap<>();
        detail.forEach((key, value) -> {
            if (key.isEmpty()) {
                throw new IllegalArgumentException("a detail key is empty");
            }
            copy.put(key, normalised(key, value));
        });
        return Collections.unmodifiableMap(copy);
    }

    private static Object normalised(String key, Object value) {
        return switch (value) {
            case String s -> s;
            case Boolean b -> b;
            case Long l -> l;
            case Integer i -> i.longValue();
            case Short s -> s.longValue();
            case Byte b -> b.longValue();
            case Double d when Double.isFinite(d) -> d;
            case Float f when Float.isFinite(f) -> f.doubleValue();
            default ->
                throw new IllegalArgumentException("detail " + key + " is a "
                        + value.getClass().getSimpleName() + ", not a string, a finite number or a boolean");
        };
    }
}
