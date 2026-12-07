package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The PR diff per (base, head), computed once and shared by every submission and proposal call (wave 2b review,
 * MCP-2 M1). A review job pins its commits, so the diff never changes for a key. The least recently used of
 * {@code capacity} entries is evicted. A failed diff is not cached. Concurrent calls for one key compute it once,
 * and calls for other keys do not wait for it.
 */
public final class DiffCache implements DiffSource {
    /** Entries kept by default: a few jobs running at once, each with one (base, head). */
    public static final int DEFAULT_CAPACITY = 8;

    private final DiffSource source;
    private final int capacity;
    private final Map<Key, Entry> entries;

    public DiffCache(DiffSource source) {
        this(source, DEFAULT_CAPACITY);
    }

    public DiffCache(DiffSource source, int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be at least 1");
        }
        this.source = source;
        this.capacity = capacity;
        this.entries = new LinkedHashMap<>(16, 0.75f, true);
    }

    private record Key(CommitSha base, CommitSha head) {}

    /** One key's diff, computed by the first caller while later callers wait on this entry only. */
    private static final class Entry {
        private Optional<PrDiff> diff = Optional.empty();

        synchronized PrDiff get(DiffSource source, Key key) {
            if (diff.isEmpty()) {
                diff = Optional.of(source.diff(key.base, key.head));
            }
            return diff.get();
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
        try {
            return entry.get(source, key);
        } catch (RuntimeException e) {
            synchronized (entries) {
                entries.remove(key, entry);
            }
            throw e;
        }
    }
}
