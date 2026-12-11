package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * {@link CodeFacts} for large synthetic graphs, indexed by target, source, path and override as the SQLite index is,
 * so a performance test measures the graph's work, not a linear scan per lookup ({@code InMemoryCodeFacts} scans every
 * reference). Built by {@link #at}, then read. Position and text lookups answer nothing.
 */
final class LargeGraphFacts implements CodeFacts {
    private static final Comparator<ReferenceFact> BY_PATH = Comparator.comparing(ReferenceFact::path)
            .thenComparingInt(ReferenceFact::line)
            .thenComparingInt(ReferenceFact::column);
    private static final Comparator<ReferenceFact> BY_LINE =
            Comparator.comparingInt(ReferenceFact::line).thenComparingInt(ReferenceFact::column);

    private final Map<CommitSha, Commit> commits = new HashMap<>();

    Commit at(CommitSha commit) {
        return commits.computeIfAbsent(commit, c -> new Commit());
    }

    private Optional<Commit> commit(CommitSha commit) {
        return Optional.ofNullable(commits.get(commit));
    }

    /** One commit's facts. */
    static final class Commit {
        private final Map<SymbolId, SymbolFact> symbols = new HashMap<>();
        private final Map<RepoPath, List<SymbolFact>> byPath = new HashMap<>();
        private final List<ReferenceFact> references = new ArrayList<>();
        private final Map<SymbolId, List<ReferenceFact>> to = new HashMap<>();
        private final Map<SymbolId, List<ReferenceFact>> from = new HashMap<>();
        private final Map<RepoPath, List<ReferenceFact>> inFile = new HashMap<>();
        private final Map<SymbolId, Set<SymbolId>> overrides = new HashMap<>();
        private final Map<SymbolId, Set<SymbolId>> overriddenBy = new HashMap<>();
        private final List<EntryPointFact> entryPoints = new ArrayList<>();
        private final Set<RepoPath> files = new HashSet<>();
        private boolean sorted;

        private Commit() {}

        Commit symbol(SymbolKind kind, String id, String path, int line) {
            SymbolId sid = SymbolId.of(id);
            RepoPath file = RepoPath.of(path);
            SymbolFact fact = new SymbolFact(
                    sid,
                    kind,
                    id,
                    id,
                    Optional.empty(),
                    new SourceLocation(file, LineRange.of(line, line + 1)),
                    new NamePosition(line, 1, 2),
                    Optional.empty(),
                    Set.of("public"),
                    List.of());
            symbols.put(sid, fact);
            byPath.computeIfAbsent(file, p -> new ArrayList<>()).add(fact);
            files.add(file);
            return this;
        }

        Commit method(String id, String path, int line) {
            return symbol(SymbolKind.METHOD, id, path, line);
        }

        Commit reference(String fromId, String toId, ReferenceKind kind, String path, int line) {
            ReferenceFact ref = new ReferenceFact(
                    SymbolId.of(fromId),
                    SymbolId.of(toId),
                    kind,
                    RepoPath.of(path),
                    line,
                    1,
                    line,
                    10,
                    Confidence.RESOLVED);
            references.add(ref);
            to.computeIfAbsent(ref.target(), k -> new ArrayList<>()).add(ref);
            from.computeIfAbsent(ref.from(), k -> new ArrayList<>()).add(ref);
            inFile.computeIfAbsent(ref.path(), k -> new ArrayList<>()).add(ref);
            sorted = false;
            return this;
        }

        Commit override(String sub, String sup) {
            overrides.computeIfAbsent(SymbolId.of(sub), k -> new HashSet<>()).add(SymbolId.of(sup));
            overriddenBy.computeIfAbsent(SymbolId.of(sup), k -> new HashSet<>()).add(SymbolId.of(sub));
            return this;
        }

        Commit entryPoint(EntryPointFact fact) {
            entryPoints.add(fact);
            return this;
        }

        /** Every reference, the count of edges a graph export has before dispatch expansion. */
        long references() {
            return references.size();
        }

        /** Call edges, the count the performance test sizes its graph by. */
        long callEdges() {
            return references.stream()
                    .filter(r -> r.kind() == ReferenceKind.CALL || r.kind() == ReferenceKind.METHOD_REF)
                    .count();
        }

        private synchronized void sort() {
            if (!sorted) {
                to.values().forEach(list -> list.sort(BY_PATH));
                from.values().forEach(list -> list.sort(BY_LINE));
                inFile.values().forEach(list -> list.sort(BY_LINE));
                sorted = true;
            }
        }
    }

    @Override
    public Optional<IndexStatus> status(CommitSha commit) {
        return commit(commit)
                .map(c -> new IndexStatus(commit, IndexStatus.State.READY, c.files.size(), 1.0, Map.of(), 0, 1));
    }

    @Override
    public Optional<SymbolFact> symbol(CommitSha commit, SymbolId id) {
        return commit(commit).flatMap(c -> Optional.ofNullable(c.symbols.get(id)));
    }

    @Override
    public Optional<SymbolId> symbolAt(CommitSha commit, RepoPath path, int line, int column) {
        return Optional.empty();
    }

    @Override
    public Optional<ReferenceFact> referenceAt(CommitSha commit, RepoPath path, int line, int column) {
        return Optional.empty();
    }

    @Override
    public List<ReferenceFact> referencesIn(CommitSha commit, RepoPath path) {
        return commit(commit)
                .map(c -> {
                    c.sort();
                    return List.copyOf(c.inFile.getOrDefault(path, List.of()));
                })
                .orElse(List.of());
    }

    @Override
    public List<SymbolFact> symbolsIn(CommitSha commit, RepoPath path) {
        return commit(commit)
                .map(c -> List.copyOf(c.byPath.getOrDefault(path, List.of())))
                .orElse(List.of());
    }

    @Override
    public Stream<SymbolFact> symbols(CommitSha commit) {
        return commit(commit).map(c -> c.symbols.values().stream()).orElse(Stream.empty());
    }

    @Override
    public Stream<ReferenceFact> references(CommitSha commit) {
        return commit(commit).map(c -> c.references.stream()).orElse(Stream.empty());
    }

    @Override
    public List<SymbolFact> search(CommitSha commit, String query, int limit) {
        return List.of();
    }

    @Override
    public List<ReferenceFact> referencesTo(CommitSha commit, SymbolId id) {
        return commit(commit)
                .map(c -> {
                    c.sort();
                    return List.copyOf(c.to.getOrDefault(id, List.of()));
                })
                .orElse(List.of());
    }

    @Override
    public List<ReferenceFact> referencesFrom(CommitSha commit, SymbolId id) {
        return commit(commit)
                .map(c -> {
                    c.sort();
                    return List.copyOf(c.from.getOrDefault(id, List.of()));
                })
                .orElse(List.of());
    }

    @Override
    public Set<SymbolId> overriddenBy(CommitSha commit, SymbolId id) {
        return commit(commit)
                .map(c -> Set.copyOf(c.overriddenBy.getOrDefault(id, Set.of())))
                .orElse(Set.of());
    }

    @Override
    public Set<SymbolId> overrides(CommitSha commit, SymbolId id) {
        return commit(commit)
                .map(c -> Set.copyOf(c.overrides.getOrDefault(id, Set.of())))
                .orElse(Set.of());
    }

    @Override
    public List<EntryPointFact> entryPoints(CommitSha commit) {
        return commit(commit).map(c -> List.copyOf(c.entryPoints)).orElse(List.of());
    }
}
