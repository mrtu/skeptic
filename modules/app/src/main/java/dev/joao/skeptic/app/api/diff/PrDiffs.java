package dev.joao.skeptic.app.api.diff;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.pr.PrSnapshot;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * The diff of a synced head, from {@link DiffSource}, with the last few kept: the workspace asks for the file list
 * and then each file's diff, and one {@code git diff} should serve them all. A diff of two pinned commits never
 * changes, so nothing is ever stale.
 */
@Component
public class PrDiffs {

    /** How many (merge-base, head) diffs are kept. */
    static final int CACHED = 4;

    private record Key(CommitSha mergeBase, CommitSha head) {}

    private final DiffSource diffs;
    private final Map<Key, PrDiff> cache = new LinkedHashMap<>(CACHED, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, PrDiff> eldest) {
            return size() > CACHED;
        }
    };

    public PrDiffs(DiffSource diffs) {
        this.diffs = diffs;
    }

    /** The three-dot diff from the snapshot's merge-base to its head, hunk starts as git prints them. */
    public PrDiff of(PrSnapshot snapshot) {
        Key key = new Key(snapshot.mergeBase(), snapshot.head());
        synchronized (cache) {
            PrDiff cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
        }
        // git runs outside the lock: two first requests may both run it, which is harmless
        PrDiff diff = diffs.diff(snapshot.mergeBase(), snapshot.head());
        synchronized (cache) {
            cache.put(key, diff);
        }
        return diff;
    }
}
