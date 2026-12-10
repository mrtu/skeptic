package dev.joao.skeptic.analyse.changes;

import dev.joao.skeptic.core.model.CommitSha;
import java.util.List;

/**
 * What a PR changed: every file of the diff with its layer, and the named symbols the hunks touch, classified.
 *
 * <p>Symbols are listed only when both sides are indexed. Otherwise {@link #symbols} is empty and
 * {@link #symbolsAvailable} is false, which a consumer must never read as "no symbol changed": the availability at
 * each side says why. A side can also be indexed and still have skipped some files ({@code skippedUnits}). A Java file
 * of the diff that such a side lists no symbols for has {@link ChangedFile#symbolsKnown()} false, and its symbols are
 * not listed. {@link #symbolsComplete} is true only when no file is in that state.
 *
 * @param base the merge-base the diff starts from
 * @param head the PR head
 * @param baseIndex the index at the merge-base
 * @param headIndex the index at the head
 * @param baseSkippedUnits source files the merge-base's index could not extract, 0 when it is not ready
 * @param headSkippedUnits source files the head's index could not extract, 0 when it is not ready
 * @param files every file of the diff, sorted by path
 * @param symbols the changed symbols, sorted by file, then first line, then id
 */
public record ChangeSet(
        CommitSha base,
        CommitSha head,
        IndexAvailability baseIndex,
        IndexAvailability headIndex,
        int baseSkippedUnits,
        int headSkippedUnits,
        List<ChangedFile> files,
        List<ChangedSymbol> symbols) {
    public ChangeSet {
        files = List.copyOf(files);
        symbols = List.copyOf(symbols);
        if (!symbols.isEmpty() && (baseIndex != IndexAvailability.READY || headIndex != IndexAvailability.READY)) {
            throw new IllegalArgumentException("symbols listed while a side is not indexed");
        }
        if (baseSkippedUnits < 0 || headSkippedUnits < 0) {
            throw new IllegalArgumentException("skipped units must not be negative");
        }
    }

    /** A change set whose indexed sides skipped no file. */
    public ChangeSet(
            CommitSha base,
            CommitSha head,
            IndexAvailability baseIndex,
            IndexAvailability headIndex,
            List<ChangedFile> files,
            List<ChangedSymbol> symbols) {
        this(base, head, baseIndex, headIndex, 0, 0, files, symbols);
    }

    /**
     * True when both sides are indexed. {@link #symbols} then answers for every file whose
     * {@link ChangedFile#symbolsKnown()} is true.
     */
    public boolean symbolsAvailable() {
        return baseIndex == IndexAvailability.READY && headIndex == IndexAvailability.READY;
    }

    /** True when both sides are indexed and every file's symbols are known, so {@link #symbols} is the whole answer. */
    public boolean symbolsComplete() {
        return symbolsAvailable() && files.stream().allMatch(ChangedFile::symbolsKnown);
    }
}
