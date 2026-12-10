package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Raw facts from the Java index for one commit: declarations, references, overrides and entry points.
 * Every query is scoped to a commit. Queries on a commit that is not indexed return empty results, so
 * callers check {@link #status} first when the difference matters.
 *
 * <p><b>Provisional until spike S1 reports.</b>
 *
 * <p>Implementation: {@code index}. Fake: {@code InMemoryCodeFacts}. Contract: {@code CodeFactsContract}.
 */
public interface CodeFacts {
    Optional<IndexStatus> status(CommitSha commit);

    Optional<SymbolFact> symbol(CommitSha commit, SymbolId id);

    /** The innermost symbol whose declaration contains the position. Columns are 1-based. */
    Optional<SymbolId> symbolAt(CommitSha commit, RepoPath path, int line, int column);

    /**
     * The reference at the given position, for go-to-definition from a use site. Returns the
     * reference whose range contains the position. Columns are 1-based.
     */
    Optional<ReferenceFact> referenceAt(CommitSha commit, RepoPath path, int line, int column);

    /** Every reference in a file, in source order. */
    List<ReferenceFact> referencesIn(CommitSha commit, RepoPath path);

    /** Every symbol declared in a file, outermost first, then in source order. */
    List<SymbolFact> symbolsIn(CommitSha commit, RepoPath path);

    /**
     * All symbols declared at the commit. Use for bulk enumeration such as graph diff and path
     * search. Symbols are streamed to avoid loading the entire index into memory. Callers must
     * close the stream (try-with-resources).
     */
    Stream<SymbolFact> symbols(CommitSha commit);

    /**
     * All references at the commit. Use for bulk enumeration such as graph diff and path search.
     * References are streamed to avoid loading the entire index into memory. Callers must close
     * the stream (try-with-resources).
     */
    Stream<ReferenceFact> references(CommitSha commit);

    /**
     * {@link #references(CommitSha)} of the given kinds only. An implementation filters where the facts are stored,
     * so a whole-commit graph diff never reads type uses and field accesses. Callers must close the stream.
     */
    default Stream<ReferenceFact> references(CommitSha commit, Set<ReferenceKind> kinds) {
        Set<ReferenceKind> wanted = Set.copyOf(kinds);
        return references(commit).filter(r -> wanted.contains(r.kind()));
    }

    /** Symbols whose simple name or id contains {@code query}, case-insensitively, at most {@code limit}. */
    List<SymbolFact> search(CommitSha commit, String query, int limit);

    /** References whose target is {@code id}, sorted by path then line. */
    List<ReferenceFact> referencesTo(CommitSha commit, SymbolId id);

    /**
     * The first {@code limit} of {@link #referencesTo(CommitSha, SymbolId)}. An implementation cuts where the facts
     * are stored, so a hot symbol's references are never all read to keep a few. A limit below 1 gives none.
     */
    default List<ReferenceFact> referencesTo(CommitSha commit, SymbolId id, int limit) {
        if (limit < 1) {
            return List.of();
        }
        return referencesTo(commit, id).stream().limit(limit).toList();
    }

    /**
     * Methods whose declaration carries an annotation of one of the given simple names, written simple or
     * qualified, in id order. An implementation filters where the facts are stored, so the tests of a commit are
     * found without reading every symbol.
     */
    default List<SymbolFact> methodsAnnotated(CommitSha commit, Set<String> simpleNames) {
        Set<String> wanted = Set.copyOf(simpleNames);
        try (Stream<SymbolFact> all = symbols(commit)) {
            return all.filter(s -> s.kind() == SymbolKind.METHOD
                            && s.annotations().stream()
                                    .anyMatch(a -> wanted.contains(a.substring(a.lastIndexOf('.') + 1))))
                    .sorted(Comparator.comparing(SymbolFact::id))
                    .toList();
        }
    }

    /** References made from inside {@code id} (not nested lambdas or classes), in source order. */
    List<ReferenceFact> referencesFrom(CommitSha commit, SymbolId id);

    /** Methods that directly override {@code id}, i.e. one level down. */
    Set<SymbolId> overriddenBy(CommitSha commit, SymbolId id);

    /** Methods that {@code id} directly overrides, i.e. one level up. */
    Set<SymbolId> overrides(CommitSha commit, SymbolId id);

    List<EntryPointFact> entryPoints(CommitSha commit);

    /**
     * Runs {@code query} against one consistent state of the facts, handing it the facts to read through. A
     * re-index swapped in or a commit pruned while it runs is then either wholly seen or not at all, never half, so a
     * query made of many reads can't take a missing half for "no callers". Nested calls join the outer snapshot.
     * Streams must be consumed inside {@code query}.
     *
     * <p>The default runs {@code query} on these facts, for implementations that never change under a reader.
     *
     * <p>To run {@link CodeIntel} queries in the same snapshot, use {@link CodeIntel#reading} with the facts handed
     * to {@code query}. An implementation that limits its readers throws {@link IndexBusyException} when none frees
     * up in time.
     */
    default <T> T snapshot(Function<CodeFacts, T> query) {
        return query.apply(this);
    }

    /**
     * The compile errors of the index these facts read, read as these facts read: in a {@link #snapshot}, through the
     * snapshot's own connection, so a caller holding one never waits for a second (wave M3b review, N20-1), and a pool
     * that stays busy is {@link IndexBusyException}. Empty for facts that hold no compile errors: a caller then uses
     * its own {@link CompileErrorSource}.
     */
    default Optional<CompileErrorSource> compileErrors() {
        return Optional.empty();
    }

    /**
     * Whether the index recorded at least one use of {@code id} at the commit. The default reads one reference, an
     * implementation answers without reading or sorting any (wave M3b review).
     */
    default boolean isReferenced(CommitSha commit, SymbolId id) {
        return !referencesTo(commit, id, 1).isEmpty();
    }
}
