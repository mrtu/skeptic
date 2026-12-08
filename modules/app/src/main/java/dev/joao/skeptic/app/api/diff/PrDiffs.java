package dev.joao.skeptic.app.api.diff;

import dev.joao.skeptic.app.api.findings.WorkspaceProblems;
import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.pr.PrSnapshot;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * The diff of a synced head, from {@link DiffSource}, with the last few kept: the workspace asks for the file list
 * and then each file's diff, and one {@code git diff} should serve them all. A diff of two pinned commits never
 * changes, so nothing is ever stale.
 *
 * <p>A diff git can't give (over {@code RealDiffSource.MAX_DIFF_BYTES}, a timeout, a git failure) is the problem
 * {@code DIFF_UNAVAILABLE} (503), and the failure is kept for {@link #FAILURE_KEPT}, so the workspace's requests do
 * not each run {@code git diff} to the cap again (A-2).
 */
@Component
public class PrDiffs {

    /** How many (merge-base, head) diffs are kept. */
    static final int CACHED = 4;

    /** How long a failed diff is answered from the cache before git is asked again. */
    static final Duration FAILURE_KEPT = Duration.ofMinutes(10);

    private record Key(CommitSha mergeBase, CommitSha head) {}

    private record Failure(String reason, Instant until) {}

    private final DiffSource diffs;
    private final Clock clock;
    private final Map<Key, Failure> failures = new LinkedHashMap<>(CACHED, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, Failure> eldest) {
            return size() > CACHED;
        }
    };
    private final Map<Key, PrDiff> cache = new LinkedHashMap<>(CACHED, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, PrDiff> eldest) {
            return size() > CACHED;
        }
    };

    public PrDiffs(DiffSource diffs, Clock clock) {
        this.diffs = diffs;
        this.clock = clock;
    }

    /** The three-dot diff from the snapshot's merge-base to its head, hunk starts as git prints them. */
    public PrDiff of(PrSnapshot snapshot) {
        Key key = new Key(snapshot.mergeBase(), snapshot.head());
        synchronized (cache) {
            PrDiff cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
            Failure failed = failures.get(key);
            if (failed != null && clock.instant().isBefore(failed.until())) {
                throw unavailable(failed.reason());
            }
        }
        // git runs outside the lock: two first requests may both run it, which is harmless
        PrDiff diff;
        try {
            diff = diffs.diff(snapshot.mergeBase(), snapshot.head());
        } catch (InfrastructureException e) {
            String reason = String.valueOf(e.getMessage());
            synchronized (cache) {
                failures.put(key, new Failure(reason, clock.instant().plus(FAILURE_KEPT)));
            }
            throw unavailable(reason);
        }
        synchronized (cache) {
            cache.put(key, diff);
            failures.remove(key);
        }
        return diff;
    }

    private static RuntimeException unavailable(String reason) {
        return WorkspaceProblems.unavailable(
                WorkspaceProblems.DIFF_UNAVAILABLE,
                "The diff of this head can't be read: git diff is over 16 MiB, timed out or failed",
                List.of(reason));
    }
}
