package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.time.Instant;
import java.util.List;

/**
 * The id map of one commit under one scope, format {@code skeptic-ids} version 1 (GRF-3): the candidate symbol ids
 * per overlay name, file and kind, for the overlay builder's {@code overlay ids}. Written and read by
 * {@link GraphExport}.
 */
public record IdsDocument(CommitSha commit, ExportScope scope, Instant generatedAt, List<Entry> entries) {
    public IdsDocument {
        entries = List.copyOf(entries);
    }

    /**
     * One overlay name in one file, of one kind.
     *
     * @param name the overlay's {@code name} form: simple type names joined by dots, then the member, no package and
     *     no parameters ({@code Outer.Inner.member}, {@code Foo.Foo} for a constructor, {@code Foo.FIELD})
     * @param ids every candidate, sorted: overloads are listed together, never collapsed
     */
    public record Entry(String name, RepoPath file, SymbolKind kind, List<SymbolId> ids) {
        public Entry {
            ids = List.copyOf(ids);
            if (ids.isEmpty()) {
                throw new IllegalArgumentException("an id map entry lists at least one id: " + name);
            }
        }
    }
}
