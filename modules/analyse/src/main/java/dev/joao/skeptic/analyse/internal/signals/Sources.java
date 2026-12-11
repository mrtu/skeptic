package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Reads the files a detector looks at, within a size cap per file and a byte budget per detector run, and notes what
 * it would not read, so a large PR costs bounded time and memory and nothing left out reads as clean.
 */
final class Sources {
    /** The largest file a detector reads. */
    static final long MAX_FILE_BYTES = 4L << 20;

    /** The most bytes one detector run reads in all. */
    static final long BUDGET_BYTES = 96L << 20;

    private final GitObjects git;
    private final Notes notes;
    private final long maxFile;
    private long left;

    Sources(GitObjects git, Notes notes) {
        this(git, notes, MAX_FILE_BYTES, BUDGET_BYTES);
    }

    Sources(GitObjects git, Notes notes, long maxFile, long budget) {
        this.git = git;
        this.notes = notes;
        this.maxFile = maxFile;
        this.left = budget;
    }

    /**
     * The file's text at the commit, decoded as UTF-8 with malformed bytes replaced. Empty when it does not exist
     * there, or when it is over the cap or the budget, which adds a note.
     */
    Optional<String> read(CommitSha commit, RepoPath path) {
        OptionalLong size = git.blobSize(commit, path);
        if (size.isEmpty()) {
            return Optional.empty();
        }
        long bytes = size.getAsLong();
        if (bytes > maxFile) {
            notes.add("not read, over " + (maxFile >> 10) + " KiB: " + Quote.of(path.value()));
            return Optional.empty();
        }
        if (bytes > left) {
            notes.add("not read, over the run's read budget: " + Quote.of(path.value()));
            return Optional.empty();
        }
        left -= bytes;
        return git.blob(commit, path).map(b -> new String(b, StandardCharsets.UTF_8));
    }
}
