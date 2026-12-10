package dev.joao.skeptic.workflows.internal.trace;

import dev.joao.skeptic.workflows.internal.trace.TraceStep.Kind;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.function.Function;

/**
 * Keeps one job's trace events to {@value #MAX_PER_SECOND} a second by coalescing {@code USAGE} steps: a usage step
 * goes out at once while fewer than {@value #MAX_PER_SECOND} events went out in the last second, else it waits and
 * the next usage step replaces it. A waiting step goes out beside the next other step once there is room, and a
 * {@code RESULT} drops it, since it carries the final usage. Other steps (tools, submissions, outcomes, text) are
 * never dropped or delayed: they come at the model's pace, a few a second, and count towards the rate. When the call
 * ends, {@link #finish()} sends a step still waiting.
 *
 * <p>Time is each sent event's own {@code at}, from the event store's clock: "now" is the latest one. The rate is
 * then never exceeded (time read late only overcounts), and a waiting usage step goes out with the next event that
 * finds room. Not thread-safe, like the runner's listener calls.
 */
public final class StepRate {

    public static final int MAX_PER_SECOND = 20;
    private static final Duration WINDOW = Duration.ofSeconds(1);

    /** Sends one step and returns the {@code at} the store gave its event. */
    private final Function<Pending, Instant> send;

    /** When the latest events went out, oldest first, at most {@link #MAX_PER_SECOND}. */
    private final Deque<Instant> sent = new ArrayDeque<>();

    private Optional<Pending> waiting = Optional.empty();

    public StepRate(Function<Pending, Instant> send) {
        this.send = send;
    }

    /** A step with the trace offset of the line that made it. */
    public record Pending(TraceSteps.Emitted step, long traceOffset) {}

    /** Sends the step now, or for a usage step possibly later. */
    public void offer(Pending step) {
        Kind kind = step.step().step().kind();
        if (kind == Kind.USAGE) {
            waiting = Optional.of(step);
            flush();
            return;
        }
        if (kind == Kind.RESULT) {
            waiting = Optional.empty();
        }
        flush();
        sendNow(step);
        flush();
    }

    /**
     * The call ended: a usage step still waiting goes out now, whatever the rate, so the last usage of a call that
     * was cancelled or stopped by the cost cap is stored (wave UXa review, UX4-6). One event more, once per call.
     */
    public void finish() {
        if (waiting.isPresent()) {
            Pending step = waiting.get();
            waiting = Optional.empty();
            sendNow(step);
        }
    }

    /** The usage step waiting for room, if any. */
    public Optional<Pending> waiting() {
        return waiting;
    }

    private void flush() {
        if (waiting.isPresent() && hasRoom()) {
            Pending step = waiting.get();
            waiting = Optional.empty();
            sendNow(step);
        }
    }

    private boolean hasRoom() {
        if (sent.size() < MAX_PER_SECOND) {
            return true;
        }
        Instant now = sent.getLast();
        return !sent.getFirst().isAfter(now.minus(WINDOW));
    }

    private void sendNow(Pending step) {
        Instant at = send.apply(step);
        sent.addLast(at);
        while (sent.size() > MAX_PER_SECOND) {
            sent.removeFirst();
        }
    }
}
