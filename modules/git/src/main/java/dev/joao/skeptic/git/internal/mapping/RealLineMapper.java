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
import java.util.Optional;

/**
 * {@link LineMapper} implementation using diff hunks.
 */
public final class RealLineMapper implements LineMapper {
    private final RealDiffSource diffs;
    private final GitObjects objects;

    public RealLineMapper(RealDiffSource diffs, GitObjects objects) {
        this.diffs = diffs;
        this.objects = objects;
    }

    @Override
    public Optional<MappedRange> map(RepoPath path, LineRange lines, CommitSha from, CommitSha to) {
        try {
            Optional<byte[]> source = objects.blob(from, path);
            if (source.isEmpty() || lines.end() > lineCount(source.get())) {
                // the file is not in the source commit, or the range runs past its end
                return Optional.empty();
            }
            PrDiff diff = diffs.between(from, to);

            // Find the file in the diff
            Optional<FileDiff> fileDiff = diff.files().stream()
                    .filter(f -> f.basePath().equals(Optional.of(path)))
                    .findFirst();

            if (fileDiff.isEmpty()) {
                // File unchanged
                return Optional.of(new MappedRange(path, lines));
            }

            FileDiff file = fileDiff.get();

            // If file was deleted, can't map
            if (file.change() == ChangeType.DELETED) {
                return Optional.empty();
            }

            // Determine target path (handle renames)
            RepoPath targetPath = file.headPath().orElse(path);

            // Build line mapping from hunks
            int[] lineMap = buildLineMap(file, lines);

            // Check if all lines in range map to consecutive lines
            if (lines.start() - 1 >= lineMap.length) {
                // Lines beyond the mapped range - no mapping available
                return Optional.empty();
            }

            int firstMapped = lineMap[lines.start() - 1];
            if (firstMapped < 0) {
                return Optional.empty();
            }

            for (int line = lines.start(); line <= lines.end(); line++) {
                if (line - 1 >= lineMap.length) {
                    return Optional.empty();
                }
                int mapped = lineMap[line - 1];
                int expected = firstMapped + (line - lines.start());
                if (mapped != expected) {
                    return Optional.empty();
                }
            }

            return Optional.of(
                    new MappedRange(targetPath, LineRange.of(firstMapped, firstMapped + lines.length() - 1)));

        } catch (IllegalArgumentException e) {
            // Commits don't share history
            return Optional.empty();
        }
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
     * Builds a line mapping array where lineMap[baseLine - 1] = headLine or -1 if deleted/changed.
     */
    private int[] buildLineMap(FileDiff file, LineRange requestedRange) {
        // Estimate max base line from hunks and requested range
        int maxBaseLine = requestedRange.end();
        for (Hunk hunk : file.hunks()) {
            int hunkMaxBase = hunk.baseStart() + hunk.baseCount();
            maxBaseLine = Math.max(maxBaseLine, hunkMaxBase);
        }

        // Build the mapping by processing hunks in order
        int[] lineMap = new int[maxBaseLine];

        // Track cumulative shift from all hunks processed so far
        int cumulativeShift = 0;
        int nextUnprocessedLine = 1;

        for (Hunk hunk : file.hunks()) {
            // Lines before this hunk map with the cumulative shift from previous hunks
            for (int baseLine = nextUnprocessedLine; baseLine < hunk.baseStart(); baseLine++) {
                if (baseLine - 1 < lineMap.length) {
                    lineMap[baseLine - 1] = baseLine + cumulativeShift;
                }
            }

            // Process lines in this hunk
            int baseLine = hunk.baseStart();
            int headLine = hunk.headStart();

            for (DiffLine line : hunk.lines()) {
                switch (line.kind()) {
                    case CONTEXT -> {
                        if (baseLine - 1 < lineMap.length) {
                            lineMap[baseLine - 1] = headLine;
                        }
                        baseLine++;
                        headLine++;
                    }
                    case REMOVED -> {
                        if (baseLine - 1 < lineMap.length) {
                            lineMap[baseLine - 1] = -1;
                        }
                        baseLine++;
                    }
                    case ADDED -> {
                        headLine++;
                    }
                }
            }

            // Update cumulative shift and next line to process
            cumulativeShift += (hunk.headCount() - hunk.baseCount());
            nextUnprocessedLine = hunk.baseStart() + hunk.baseCount();
        }

        // Lines after all hunks map with the final cumulative shift
        for (int baseLine = nextUnprocessedLine; baseLine <= maxBaseLine; baseLine++) {
            if (baseLine - 1 < lineMap.length) {
                lineMap[baseLine - 1] = baseLine + cumulativeShift;
            }
        }

        return lineMap;
    }
}
