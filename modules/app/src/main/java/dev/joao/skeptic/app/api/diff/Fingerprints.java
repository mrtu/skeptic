package dev.joao.skeptic.app.api.diff;

import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalLong;
import org.springframework.stereotype.Component;

/**
 * What a changed file is at a head, for the viewed marks: a hash of its content there, or of its content at the
 * merge-base for a deletion. Equal fingerprints mean the reviewer would see the same file.
 *
 * <p>A file at a commit never changes, so each (commit, path) is hashed once and kept: {@code /files} asks for the
 * fingerprint of every viewed file on every call, and reading each blob again grew with the files viewed (A-3).
 */
@Component
public class Fingerprints {

    /** Files above this size are fingerprinted by size, not read. */
    static final long READ_LIMIT = 32L * 1024 * 1024;

    /** What a blob git could not give fingerprints as. Never cached (F14-2). */
    static final String MISSING = "missing";

    /** How many (commit, path) fingerprints are kept. */
    static final int CACHED = 4096;

    private record Key(CommitSha commit, RepoPath path) {}

    private final GitObjects git;
    private final Map<Key, String> cache = new LinkedHashMap<>(256, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, String> eldest) {
            return size() > CACHED;
        }
    };

    public Fingerprints(GitObjects git) {
        this.git = git;
    }

    /** The file's fingerprint at the diff's head. */
    public String of(PrDiff diff, FileDiff file) {
        if (file.headPath().isPresent()) {
            return "head:" + contentHash(diff.head(), file.headPath().get());
        }
        return "deleted:" + contentHash(diff.mergeBase(), file.basePath().orElseThrow());
    }

    private String contentHash(CommitSha commit, RepoPath path) {
        Key key = new Key(commit, path);
        synchronized (cache) {
            String cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
        }
        // git runs outside the lock: two first requests may both read the blob, which is harmless
        String hash = read(commit, path);
        if (hash.equals(MISSING)) {
            // F14-2: a blob git could not give may be a timeout under load, so it is asked again next time
            return hash;
        }
        synchronized (cache) {
            cache.put(key, hash);
        }
        return hash;
    }

    private String read(CommitSha commit, RepoPath path) {
        OptionalLong size = git.blobSize(commit, path);
        if (size.isEmpty()) {
            return MISSING;
        }
        if (size.getAsLong() > READ_LIMIT) {
            return "size-" + size.getAsLong();
        }
        return git.blob(commit, path).map(Fingerprints::sha256).orElse(MISSING);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
