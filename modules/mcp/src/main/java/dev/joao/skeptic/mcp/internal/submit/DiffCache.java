package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * The PR diff per (base, head), computed once and shared by every submission and proposal call (wave 2b review,
 * MCP-2 M1). A review job pins its commits, so the diff never changes for a key. The least recently used of
 * {@code capacity} entries is evicted. Concurrent calls for one key compute it once, and calls for other keys do not
 * wait for it.
 *
 * <p>A failed diff is cached for {@link #FAILURE_TTL} and rethrown to every call in that time, then computed again
 * (wave 3 review, F3-2). A diff that timed out after 30 s would otherwise be run again, in full, by each anchored
 * submission. The time is read from a monotonic ticker, since only a duration is measured.
 */
public final class DiffCache implements DiffSource {
    /** Entries kept by default: a few jobs running at once, each with one (base, head). */
    public static final int DEFAULT_CAPACITY = 8;

    /** How long a failure is remembered: long enough to spare a burst of calls, short enough to retry soon. */
    public static final Duration FAILURE_TTL = Duration.ofSeconds(60);

    private final DiffSource source;
    private final int capacity;
    private final LongSupplier nanoTicker;
    private final Duration failureTtl;
    private final Map<Key, Entry> entries;

    public DiffCache(DiffSource source) {
        this(source, DEFAULT_CAPACITY);
    }

    public DiffCache(DiffSource source, int capacity) {
        this(source, capacity, System::nanoTime, FAILURE_TTL);
    }

    /**
     * @param nanoTicker monotonic nanoseconds, {@code System::nanoTime} outside tests
     * @param failureTtl how long a failure is rethrown without computing the diff again
     */
    public DiffCache(DiffSource source, int capacity, LongSupplier nanoTicker, Duration failureTtl) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be at least 1");
        }
        if (failureTtl.isNegative()) {
            throw new IllegalArgumentException("failureTtl must not be negative");
        }
        this.source = source;
        this.capacity = capacity;
        this.nanoTicker = nanoTicker;
        this.failureTtl = failureTtl;
        this.entries = new LinkedHashMap<>(16, 0.75f, true);
    }

    private record Key(CommitSha base, CommitSha head) {}

    /** One key's diff or recent failure, computed by the first caller while later callers wait on this entry only. */
    private final class Entry {
        private Optional<PrDiff> diff = Optional.empty();
        private Optional<RuntimeException> failure = Optional.empty();
        private long failedAt;

        synchronized PrDiff get(Key key) {
            if (diff.isPresent()) {
                return diff.get();
            }
            if (failure.isPresent() && nanoTicker.getAsLong() - failedAt < failureTtl.toNanos()) {
                throw failure.get();
            }
            try {
                diff = Optional.of(source.diff(key.base, key.head));
                failure = Optional.empty();
                return diff.get();
            } catch (RuntimeException e) {
                failure = Optional.of(e);
                failedAt = nanoTicker.getAsLong();
                throw e;
            }
        }
    }

    @Override
    public PrDiff diff(CommitSha base, CommitSha head) {
        Key key = new Key(base, head);
        Entry entry;
        synchronized (entries) {
            entry = entries.computeIfAbsent(key, k -> new Entry());
            while (entries.size() > capacity) {
                Key eldest = entries.keySet().iterator().next();
                entries.remove(eldest);
            }
        }
        return entry.get(key);
    }
}
