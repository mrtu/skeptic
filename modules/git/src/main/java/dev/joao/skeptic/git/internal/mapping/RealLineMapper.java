package dev.joao.skeptic.git.internal.mapping;

import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.git.internal.diff.RealDiffSource;
import dev.joao.skeptic.git.internal.diff.UnknownCommitException;
import java.util.LinkedHashMap;
import java.util.Optional;

/**
 * {@link LineMapper} implementation using diff hunks. The direct diff between two commits is computed once and kept
 * for the last {@value #CACHED_DIFFS} pairs, since remapping a review's anchors asks about the same pair many times.
 * The cache is also bounded by size: parsed diffs are kept while their estimated heap use stays within
 * {@link #DEFAULT_CACHE_BYTES}, least recently used evicted first, and a diff bigger than the whole budget is not
 * kept at all (wave 3 review, F1-5). An unknown commit maps nothing. Every other failure (a timeout, output over the
 * cap, a parse error) propagates, so it is never mistaken for "this line changed".
 */
public final class RealLineMapper implements LineMapper {
    static final int CACHED_DIFFS = 8;

    /** Estimated heap the cached diffs may take together: 32 MiB. */
    static final long DEFAULT_CACHE_BYTES = 32L * 1024 * 1024;

    private final RealDiffSource diffs;
    private final GitObjects objects;
    private final long cacheBytes;
    private final LinkedHashMap<Pair, Cached> cache = new LinkedHashMap<>(16, 0.75f, true);
    private long cachedBytes;

    private record Pair(CommitSha from, CommitSha to) {}

    private record Cached(PrDiff diff, long bytes) {}

    public RealLineMapper(RealDiffSource diffs, GitObjects objects) {
        this(diffs, objects, DEFAULT_CACHE_BYTES);
    }

    RealLineMapper(RealDiffSource diffs, GitObjects objects, long cacheBytes) {
        if (cacheBytes < 0) {
            throw new IllegalArgumentException("cacheBytes must not be negative");
        }
        this.diffs = diffs;
        this.objects = objects;
        this.cacheBytes = cacheBytes;
    }

    @Override
    public Optional<MappedRange> map(RepoPath path, LineRange lines, CommitSha from, CommitSha to) {
        Optional<byte[]> source = objects.blob(from, path);
        if (source.isEmpty() || lines.end() > lineCount(source.get())) {
            // the file is not in the source commit, or the range runs past its end
            return Optional.empty();
        }
        PrDiff diff;
        try {
            diff = diff(from, to);
        } catch (UnknownCommitException e) {
            return Optional.empty();
        }

        Optional<FileDiff> fileDiff = diff.files().stream()
                .filter(f -> f.basePath().equals(Optional.of(path)))
                .findFirst();
        if (fileDiff.isEmpty()) {
            // unchanged
            return Optional.of(new MappedRange(path, lines));
        }
        FileDiff file = fileDiff.get();
        if (file.change() == ChangeType.DELETED || file.binary()) {
            // a changed binary file has no hunks, so no line of it is known to be unchanged
            return Optional.empty();
        }
        RepoPath targetPath = file.headPath().orElse(path);

        int[] lineMap = buildLineMap(file, lines);
        int firstMapped = lineMap[lines.start() - 1];
        if (firstMapped < 0) {
            return Optional.empty();
        }
        for (int line = lines.start(); line <= lines.end(); line++) {
            if (lineMap[line - 1] != firstMapped + (line - lines.start())) {
                return Optional.empty();
            }
        }
        return Optional.of(new MappedRange(targetPath, LineRange.of(firstMapped, firstMapped + lines.length() - 1)));
    }

    private PrDiff diff(CommitSha from, CommitSha to) {
        Pair key = new Pair(from, to);
        synchronized (cache) {
            Cached cached = cache.get(key);
            if (cached != null) {
                return cached.diff();
            }
        }
        PrDiff diff = diffs.between(from, to);
        long bytes = weight(diff);
        if (bytes > cacheBytes) {
            return diff;
        }
        synchronized (cache) {
            Cached previous = cache.put(key, new Cached(diff, bytes));
            cachedBytes += bytes - (previous == null ? 0 : previous.bytes());
            var eldest = cache.entrySet().iterator();
            while (cache.size() > CACHED_DIFFS || cachedBytes > cacheBytes) {
                cachedBytes -= eldest.next().getValue().bytes();
                eldest.remove();
            }
        }
        return diff;
    }

    /** The estimated bytes of the diffs cached now, for tests. */
    long cachedBytes() {
        synchronized (cache) {
            return cachedBytes;
        }
    }

    /**
     * A rough estimate of a parsed diff's heap use: each line's text as Latin-1 or UTF-16 plus its objects, and a
     * fixed cost per file and hunk. It errs high, so the budget is never exceeded by much.
     */
    static long weight(PrDiff diff) {
        long bytes = 64;
        for (FileDiff file : diff.files()) {
            bytes += 256;
            bytes += 2L * file.path().value().length();
            for (Hunk hunk : file.hunks()) {
                bytes += 64;
                for (DiffLine line : hunk.lines()) {
                    bytes += 96 + 2L * line.text().length();
                }
            }
        }
        return bytes;
    }

    private static int lineCount(byte[] content) {
        if (content.length == 0) {
            return 0;
        }
        int count = 0;
        for (byte b : content) {
            if (b == '\n') {
                count++;
            }
        }
        return content[content.length - 1] == '\n' ? count : count + 1;
    }

    /**
     * {@code map[baseLine - 1]} is the head line of each base line up to the requested range's end, or -1 for a
     * removed line. Lines outside hunks shift by the hunks before them. A hunk with an empty base side
     * ({@code -N,0}) inserts after line N, so line N itself is outside it.
     */
    private static int[] buildLineMap(FileDiff file, LineRange requested) {
        int max = requested.end();
        int[] map = new int[max];
        int shift = 0;
        int next = 1;
        for (Hunk hunk : file.hunks()) {
            int firstBase = hunk.baseCount() == 0 ? hunk.baseStart() + 1 : hunk.baseStart();
            for (int base = next; base < firstBase && base <= max; base++) {
                map[base - 1] = base + shift;
            }
            for (DiffLine line : hunk.lines()) {
                if (line.kind() == DiffLine.Kind.ADDED) {
                    continue;
                }
                int base = line.baseLine().orElseThrow();
                if (base <= max) {
                    map[base - 1] = line.kind() == DiffLine.Kind.CONTEXT
                            ? line.headLine().orElseThrow()
                            : -1;
                }
            }
            shift += hunk.headCount() - hunk.baseCount();
            next = firstBase + hunk.baseCount();
        }
        for (int base = next; base <= max; base++) {
            map[base - 1] = base + shift;
        }
        return map;
    }
}
