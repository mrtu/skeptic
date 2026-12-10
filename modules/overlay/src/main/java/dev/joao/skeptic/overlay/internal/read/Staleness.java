package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Whether a file changed between the overlay commit and a viewed commit, from Skeptic's main clone (the overlay
 * checkout is shallow). Stale means the blob differs, the file is gone at the viewed commit, or it cannot be told: no
 * overlay commit, no file, a file too big to compare, or git failing. Answers are cached, since both commits are fixed.
 */
public final class Staleness {
    private static final int CACHE_SIZE = 10_000;

    private final GitObjects git;
    private final long maxCompareBytes;
    private final Map<Key, Boolean> cache = new LinkedHashMap<>(256, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, Boolean> eldest) {
            return size() > CACHE_SIZE;
        }
    };

    private record Key(CommitSha overlay, CommitSha viewed, RepoPath file) {}

    public Staleness(GitObjects git, long maxCompareBytes) {
        this.git = git;
        this.maxCompareBytes = maxCompareBytes;
    }

    public boolean stale(Optional<CommitSha> overlay, Optional<RepoPath> file, CommitSha viewed) {
        if (overlay.isEmpty() || file.isEmpty()) {
            return true;
        }
        Key key = new Key(overlay.get(), viewed, file.get());
        synchronized (cache) {
            Boolean known = cache.get(key);
            if (known != null) {
                return known;
            }
        }
        boolean stale;
        try {
            stale = compare(overlay.get(), viewed, file.get());
        } catch (RuntimeException e) {
            // Not cached: git may answer next time
            return true;
        }
        synchronized (cache) {
            cache.put(key, stale);
        }
        return stale;
    }

    private boolean compare(CommitSha overlay, CommitSha viewed, RepoPath file) {
        OptionalLong atViewed = git.blobSize(viewed, file);
        if (atViewed.isEmpty()) {
            return true;
        }
        if (overlay.equals(viewed)) {
            return false;
        }
        OptionalLong atOverlay = git.blobSize(overlay, file);
        if (atOverlay.isEmpty() || atOverlay.getAsLong() != atViewed.getAsLong()) {
            return true;
        }
        if (atViewed.getAsLong() > maxCompareBytes) {
            return true;
        }
        Optional<byte[]> a = git.blob(overlay, file);
        Optional<byte[]> b = git.blob(viewed, file);
        return a.isEmpty() || b.isEmpty() || !Arrays.equals(a.get(), b.get());
    }
}
