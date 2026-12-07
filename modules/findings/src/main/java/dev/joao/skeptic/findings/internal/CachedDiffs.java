package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The sink's diffs, the last few (base, head) pairs kept. A review submits many findings against one pair, so only
 * the first submission pays for {@code git diff} (F5-2). Thread-safe. A failed diff is not cached.
 */
final class CachedDiffs implements DiffSource {
    static final int MAX_ENTRIES = 4;

    private final DiffSource delegate;
    private final Map<String, PrDiff> cache = new LinkedHashMap<>(MAX_ENTRIES, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, PrDiff> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    CachedDiffs(DiffSource delegate) {
        this.delegate = delegate;
    }

    @Override
    public PrDiff diff(CommitSha base, CommitSha head) {
        String key = base.hex() + ".." + head.hex();
        synchronized (cache) {
            PrDiff cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
        }
        // Outside the lock: two first calls for one pair may both compute, which is harmless
        PrDiff diff = delegate.diff(base, head);
        synchronized (cache) {
            cache.put(key, diff);
        }
        return diff;
    }
}
