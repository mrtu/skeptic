package dev.joao.skeptic.graph.internal.query;

import java.time.Duration;

/**
 * When a long search stops, cut, beside the interrupt check (wave M3b review, N20-2): only the MCP runner interrupts,
 * so a REST search, whose browser may have gone, would otherwise read on to the end with its read connection. Read on
 * the monotonic clock, as a timeout, not the time of day.
 */
public final class Deadline {
    /** No deadline: only an interrupt stops the search. */
    public static final Deadline NONE = new Deadline(Long.MAX_VALUE, false);

    private final long end;
    private final boolean bounded;

    private Deadline(long end, boolean bounded) {
        this.end = end;
        this.bounded = bounded;
    }

    /** A deadline {@code time} from now. */
    public static Deadline after(Duration time) {
        return new Deadline(System.nanoTime() + time.toNanos(), true);
    }

    /**
     * True once the deadline passed, so the caller stops and says its answer is cut. Throws as {@link Interrupts#check}
     * does when the thread was interrupted.
     */
    public boolean passed() {
        Interrupts.check();
        return expired();
    }

    /** True once the deadline passed, without the interrupt check: to tell a search cut at its time afterwards. */
    public boolean expired() {
        return bounded && System.nanoTime() - end >= 0;
    }
}
