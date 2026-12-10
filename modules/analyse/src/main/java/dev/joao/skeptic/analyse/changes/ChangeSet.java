package dev.joao.skeptic.analyse.changes;

import dev.joao.skeptic.core.model.CommitSha;
import java.util.List;

/**
 * What a PR changed: every file of the diff with its layer, and the named symbols the hunks touch, classified.
 *
 * <p>Symbols are listed only when both sides are indexed. Otherwise {@link #symbols} is empty and
 * {@link #symbolsAvailable} is false, which a consumer must never read as "no symbol changed": the availability at
 * each side says why.
 *
 * @param base the merge-base the diff starts from
 * @param head the PR head
 * @param baseIndex the index at the merge-base
 * @param headIndex the index at the head
 * @param files every file of the diff, sorted by path
 * @param symbols the changed symbols, sorted by file, then first line, then id
 */
public record ChangeSet(
        CommitSha base,
        CommitSha head,
        IndexAvailability baseIndex,
        IndexAvailability headIndex,
        List<ChangedFile> files,
        List<ChangedSymbol> symbols) {
    public ChangeSet {
        files = List.copyOf(files);
        symbols = List.copyOf(symbols);
        if (!symbols.isEmpty() && (baseIndex != IndexAvailability.READY || headIndex != IndexAvailability.READY)) {
            throw new IllegalArgumentException("symbols listed while a side is not indexed");
        }
    }

    /** True when both sides are indexed, so {@link #symbols} is the whole answer. */
    public boolean symbolsAvailable() {
        return baseIndex == IndexAvailability.READY && headIndex == IndexAvailability.READY;
    }
}
