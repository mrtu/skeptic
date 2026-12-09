package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * {@link CodeFacts} built by hand, one commit at a time.
 *
 * <pre>{@code
 * var facts = new InMemoryCodeFacts();
 * facts.at(commit)
 *         .type("a.Foo", "src/Foo.java", 1, 20)
 *         .method("a.Foo#bar()", "src/Foo.java", 3, 8)
 *         .call("a.Foo#bar()", "a.Baz#qux()", "src/Foo.java", 5);
 * }</pre>
 */
public final class InMemoryCodeFacts implements CodeFacts {
    private final Map<CommitSha, CommitFacts> commits = new HashMap<>();

    /** Facts for one commit. Adding to it marks the commit indexed. */
    public CommitFacts at(CommitSha commit) {
        return commits.computeIfAbsent(commit, CommitFacts::new);
    }

    private Optional<CommitFacts> facts(CommitSha commit) {
        return Optional.ofNullable(commits.get(commit));
    }

    @Override
    public Optional<IndexStatus> status(CommitSha commit) {
        return facts(commit)
                .map(f -> new IndexStatus(
                        commit,
                        IndexStatus.State.READY,
                        (int) f.symbols.values().stream()
                                .map(s -> s.location().path())
                                .distinct()
                                .count(),
                        1.0,
                        Map.of(),
                        f.skippedUnits,
                        f.run));
    }

    @Override
    public Optional<SymbolFact> symbol(CommitSha commit, SymbolId id) {
        return facts(commit).flatMap(f -> Optional.ofNullable(f.symbols.get(id)));
    }

    /**
     * The innermost symbol around the position: the fewest lines, then the latest start. A symbol added with
     * columns ({@link CommitFacts#symbol(SymbolFact, int, int)}) contains a position on its first line from its
     * start column, and on its last line before its end column. Others cover their lines whole.
     */
    @Override
    public Optional<SymbolId> symbolAt(CommitSha commit, RepoPath path, int line, int column) {
        return facts(commit)
                .flatMap(f -> f.symbols.values().stream()
                        .filter(s -> s.location().path().equals(path) && f.contains(s, line, column))
                        .min(Comparator.<SymbolFact>comparingInt(
                                        s -> s.location().lines().length())
                                .thenComparing(Comparator.<SymbolFact>comparingInt(
                                                s -> s.location().lines().start())
                                        .reversed())
                                .thenComparing(Comparator.<SymbolFact>comparingInt(f::startColumn)
                                        .reversed()))
                        .map(SymbolFact::id));
    }

    @Override
    public Optional<ReferenceFact> referenceAt(CommitSha commit, RepoPath path, int line, int column) {
        return facts(commit)
                .flatMap(f -> f.references.stream()
                        .filter(r -> r.path().equals(path)
                                && r.line() == line
                                && r.column() <= column
                                && column < r.endColumn())
                        .findFirst());
    }

    @Override
    public List<ReferenceFact> referencesIn(CommitSha commit, RepoPath path) {
        return facts(commit)
                .map(f -> f.references.stream()
                        .filter(r -> r.path().equals(path))
                        .sorted(Comparator.comparingInt(ReferenceFact::line).thenComparingInt(ReferenceFact::column))
                        .toList())
                .orElse(List.of());
    }

    @Override
    public List<SymbolFact> symbolsIn(CommitSha commit, RepoPath path) {
        return facts(commit)
                .map(f -> f.symbols.values().stream()
                        .filter(s -> s.location().path().equals(path))
                        .sorted(Comparator.<SymbolFact>comparingInt(
                                        s -> s.location().lines().start())
                                .thenComparing(s -> -s.location().lines().length()))
                        .toList())
                .orElse(List.of());
    }

    @Override
    public List<SymbolFact> search(CommitSha commit, String query, int limit) {
        String q = query.toLowerCase(Locale.ROOT);
        return facts(commit)
                .map(f -> f.symbols.values().stream()
                        .filter(s -> s.name().toLowerCase(Locale.ROOT).contains(q)
                                || s.id().value().toLowerCase(Locale.ROOT).contains(q))
                        .sorted(Comparator.comparing(SymbolFact::id))
                        .limit(limit)
                        .toList())
                .orElse(List.of());
    }

    @Override
    public List<ReferenceFact> referencesTo(CommitSha commit, SymbolId id) {
        return facts(commit)
                .map(f -> f.references.stream()
                        .filter(r -> r.target().equals(id))
                        .sorted(Comparator.comparing(ReferenceFact::path)
                                .thenComparingInt(ReferenceFact::line)
                                .thenComparingInt(ReferenceFact::column))
                        .toList())
                .orElse(List.of());
    }

    @Override
    public List<ReferenceFact> referencesFrom(CommitSha commit, SymbolId id) {
        return facts(commit)
                .map(f -> f.references.stream()
                        .filter(r -> r.from().equals(id))
                        .sorted(Comparator.comparingInt(ReferenceFact::line).thenComparingInt(ReferenceFact::column))
                        .toList())
                .orElse(List.of());
    }

    @Override
    public Set<SymbolId> overriddenBy(CommitSha commit, SymbolId id) {
        return facts(commit)
                .map(f -> f.overrides.entrySet().stream()
                        .filter(e -> e.getValue().contains(id))
                        .map(Map.Entry::getKey)
                        .collect(Collectors.toUnmodifiableSet()))
                .orElse(Set.of());
    }

    @Override
    public Set<SymbolId> overrides(CommitSha commit, SymbolId id) {
        return facts(commit)
                .map(f -> Set.copyOf(f.overrides.getOrDefault(id, List.of())))
                .orElse(Set.of());
    }

    @Override
    public List<EntryPointFact> entryPoints(CommitSha commit) {
        return facts(commit).map(f -> List.copyOf(f.entryPoints)).orElse(List.of());
    }

    @Override
    public Stream<SymbolFact> symbols(CommitSha commit) {
        return facts(commit).map(f -> f.symbols.values().stream()).orElse(Stream.empty());
    }

    @Override
    public Stream<ReferenceFact> references(CommitSha commit) {
        return facts(commit).map(f -> f.references.stream()).orElse(Stream.empty());
    }

    /** Builder for one commit's facts. Ids are written as strings for brevity. */
    public static final class CommitFacts {
        private final CommitSha commit;
        private final Map<SymbolId, SymbolFact> symbols = new LinkedHashMap<>();
        private final Map<SymbolId, int[]> columns = new HashMap<>();
        private final List<ReferenceFact> references = new ArrayList<>();
        private final Map<SymbolId, List<SymbolId>> overrides = new HashMap<>();
        private final List<EntryPointFact> entryPoints = new ArrayList<>();
        private int skippedUnits;

        /** Bumped by every change, so the status names a new run whenever the facts change. */
        private long run = 1;

        private CommitFacts(CommitSha commit) {
            this.commit = commit;
        }

        /** Source files the index skipped, reported by the status. */
        public CommitFacts skippedUnits(int count) {
            skippedUnits = count;
            run++;
            return this;
        }

        public CommitSha commit() {
            return commit;
        }

        public CommitFacts symbol(SymbolFact fact) {
            symbols.put(fact.id(), fact);
            columns.remove(fact.id());
            run++;
            return this;
        }

        /**
         * A symbol whose declaration starts at {@code startColumn} on its first line and ends before
         * {@code endColumn} on its last, as the index records it. Columns are 1-based.
         */
        public CommitFacts symbol(SymbolFact fact, int startColumn, int endColumn) {
            symbols.put(fact.id(), fact);
            columns.put(fact.id(), new int[] {startColumn, endColumn});
            run++;
            return this;
        }

        private int startColumn(SymbolFact fact) {
            int[] range = columns.get(fact.id());
            return range == null ? 1 : range[0];
        }

        private boolean contains(SymbolFact fact, int line, int column) {
            LineRange lines = fact.location().lines();
            if (!lines.contains(line)) {
                return false;
            }
            int[] range = columns.get(fact.id());
            if (range == null) {
                return true;
            }
            return (line != lines.start() || column >= range[0]) && (line != lines.end() || column < range[1]);
        }

        public CommitFacts symbol(SymbolKind kind, String id, String path, int startLine, int endLine) {
            SymbolId sid = SymbolId.of(id);
            Optional<SymbolId> enclosing = symbols.values().stream()
                    .filter(s -> s.location().path().value().equals(path)
                            && s.location().lines().contains(startLine)
                            && s.location().lines().contains(endLine))
                    .min(Comparator.comparingInt(s -> s.location().lines().length()))
                    .map(SymbolFact::id);
            String name = kind == SymbolKind.CONSTRUCTOR ? "<init>" : simpleName(sid);
            return symbol(new SymbolFact(
                    sid,
                    kind,
                    name,
                    name,
                    Optional.empty(),
                    new SourceLocation(RepoPath.of(path), LineRange.of(startLine, endLine)),
                    new NamePosition(startLine, 1, name.length() + 1),
                    enclosing,
                    Set.of("public"),
                    List.of()));
        }

        private static String simpleName(SymbolId id) {
            if (id.isType()) {
                String t = id.typeName();
                return t.substring(Math.max(t.lastIndexOf('.'), t.lastIndexOf('$')) + 1);
            }
            String m = id.member();
            int paren = m.indexOf('(');
            String name = paren < 0 ? m : m.substring(0, paren);
            int dollar = id.value().lastIndexOf('$');
            return dollar > id.value().indexOf('#') ? id.value().substring(dollar + 1) : name;
        }

        public CommitFacts type(String id, String path, int startLine, int endLine) {
            return symbol(SymbolKind.CLASS, id, path, startLine, endLine);
        }

        public CommitFacts iface(String id, String path, int startLine, int endLine) {
            return symbol(SymbolKind.INTERFACE, id, path, startLine, endLine);
        }

        public CommitFacts method(String id, String path, int startLine, int endLine) {
            return symbol(SymbolKind.METHOD, id, path, startLine, endLine);
        }

        public CommitFacts reference(ReferenceFact fact) {
            references.add(fact);
            run++;
            return this;
        }

        public CommitFacts call(String from, String to, String path, int line) {
            return reference(new ReferenceFact(
                    SymbolId.of(from),
                    SymbolId.of(to),
                    ReferenceKind.CALL,
                    RepoPath.of(path),
                    line,
                    1,
                    line,
                    10,
                    Confidence.RESOLVED));
        }

        /** A {@code super.m()} call from {@code from} to {@code to}. */
        public CommitFacts superCall(String from, String to, String path, int line) {
            return reference(new ReferenceFact(
                    SymbolId.of(from),
                    SymbolId.of(to),
                    ReferenceKind.SUPER_CALL,
                    RepoPath.of(path),
                    line,
                    1,
                    line,
                    10,
                    Confidence.RESOLVED));
        }

        public CommitFacts methodRef(String from, String to, String path, int line) {
            return reference(new ReferenceFact(
                    SymbolId.of(from),
                    SymbolId.of(to),
                    ReferenceKind.METHOD_REF,
                    RepoPath.of(path),
                    line,
                    1,
                    line,
                    10,
                    Confidence.RESOLVED));
        }

        /** {@code sub} directly overrides {@code sup}. */
        public CommitFacts override(String sub, String sup) {
            overrides.computeIfAbsent(SymbolId.of(sub), k -> new ArrayList<>()).add(SymbolId.of(sup));
            run++;
            return this;
        }

        public CommitFacts entryPoint(String symbol, EntryPointKind kind, String displayName) {
            return entryPoint(new EntryPointFact(SymbolId.of(symbol), kind, displayName, false, Map.of()));
        }

        public CommitFacts entryPoint(EntryPointFact fact) {
            entryPoints.add(fact);
            run++;
            return this;
        }
    }
}
