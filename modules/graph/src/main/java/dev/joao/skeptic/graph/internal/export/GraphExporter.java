package dev.joao.skeptic.graph.internal.export;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.graph.ExportScope;
import dev.joao.skeptic.graph.GraphDocument;
import dev.joao.skeptic.graph.GraphDocument.Edge;
import dev.joao.skeptic.graph.GraphDocument.EntryPoint;
import dev.joao.skeptic.graph.GraphDocument.Resolution;
import dev.joao.skeptic.graph.GraphDocument.Symbol;
import dev.joao.skeptic.graph.IdsDocument;
import dev.joao.skeptic.graph.internal.paths.CrossCuttingSymbols;
import dev.joao.skeptic.graph.internal.query.CallGraph;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * Builds the graph export and the id map of one {@code READY} commit from its facts (GRF-3). The caller checks the
 * commit's state and runs this inside one {@link CodeFacts#snapshot}.
 *
 * <p>Reads: the commit's symbols once (streamed, filtered by scope), each file's references once, one
 * {@code overrides} per method under the scope, one {@code symbol} and the {@code overriddenBy} walk per distinct call
 * target, the entry points, and the cross-cutting symbols as GRF-2 reads them.
 */
public final class GraphExporter {
    /** The reference kinds a call through an overridden method is expanded for, as the caller search expands them. */
    private static final Set<ReferenceKind> DISPATCHED = EnumSet.of(ReferenceKind.CALL, ReferenceKind.METHOD_REF);

    /** The detail keys of IDX-2 the export reads: the wrapper a fetcher passes through, and where it was registered. */
    private static final String WRAPPER = CrossCuttingSymbols.WRAPPER;

    private static final String AT = "at";

    private static final Comparator<SymbolFact> SOURCE_ORDER = Comparator.comparing(
                    (SymbolFact s) -> s.location().path())
            .thenComparingInt(s -> s.location().lines().start())
            .thenComparing(SymbolFact::id);

    private final CodeFacts facts;
    private final CommitSha commit;
    private final ExportScope scope;

    public GraphExporter(CodeFacts facts, CommitSha commit, ExportScope scope) {
        this.facts = facts;
        this.commit = commit;
        this.scope = scope;
    }

    /** The symbols declared under the scope, in path, line and id order. */
    private List<SymbolFact> declared() {
        try (Stream<SymbolFact> all = facts.symbols(commit)) {
            return all.filter(s -> scope.covers(s.location().path()))
                    .sorted(SOURCE_ORDER)
                    .toList();
        }
    }

    public GraphDocument graph(Instant generatedAt, String generatedBy) {
        List<SymbolFact> declared = declared();
        int skipped = 0;
        List<Symbol> symbols = new ArrayList<>(declared.size());
        Set<SymbolId> exported = new HashSet<>();
        Set<RepoPath> files = new LinkedHashSet<>();
        for (SymbolFact s : declared) {
            files.add(s.location().path());
            if (!ExportIds.portable(s.id())) {
                skipped++;
                continue;
            }
            exported.add(s.id());
            symbols.add(symbol(s));
        }

        List<EntryPointFact> entryFacts = facts.entryPoints(commit);
        CallGraph graph = new CallGraph(facts, commit);
        CrossCuttingSymbols crossCutting = CrossCuttingSymbols.of(graph, entryFacts);
        Wrappers wrappers = Wrappers.of(entryFacts);
        Dispatch dispatch = new Dispatch(graph);

        List<Edge> edges = new ArrayList<>();
        for (RepoPath file : files) {
            List<ReferenceFact> refs = facts.referencesIn(commit, file);
            Map<SymbolId, List<ReferenceFact>> byFrom = wrappers.in(file) ? byFrom(refs) : Map.of();
            for (ReferenceFact ref : refs) {
                if (!ExportIds.portable(ref.from()) || !ExportIds.portableTarget(ref.target())) {
                    skipped++;
                    continue;
                }
                Resolution resolution = resolution(ref.confidence());
                Optional<SymbolId> wrapper = wrappers.wrapperOf(ref, byFrom.getOrDefault(ref.from(), List.of()));
                boolean marked = wrapper.isPresent()
                        || crossCutting.of(ref.from()).isPresent()
                        || crossCutting.of(ref.target()).isPresent();
                edges.add(new Edge(ref.from(), ref.target(), ref.kind(), resolution, ref.line(), wrapper, marked));
                if (DISPATCHED.contains(ref.kind())) {
                    Resolution expanded = resolution == Resolution.NAME ? Resolution.NAME : Resolution.DISPATCH;
                    for (SymbolId override : dispatch.overridesOf(ref.target())) {
                        boolean through = marked || crossCutting.of(override).isPresent();
                        edges.add(new Edge(
                                ref.from(),
                                override,
                                ref.kind(),
                                expanded,
                                ref.line(),
                                Optional.of(ref.target()),
                                through));
                    }
                }
            }
        }

        List<EntryPoint> entryPoints = new ArrayList<>();
        for (EntryPointFact e : entryFacts) {
            if (exported.contains(e.symbol())) {
                entryPoints.add(new EntryPoint(e.symbol(), e.kind(), e.displayName(), e.crossCutting(), e.detail()));
            }
        }
        entryPoints.sort(Comparator.comparing(EntryPoint::symbol)
                .thenComparing(EntryPoint::kind)
                .thenComparing(EntryPoint::display));
        return new GraphDocument(commit, scope, generatedAt, generatedBy, symbols, edges, entryPoints, skipped);
    }

    private Symbol symbol(SymbolFact s) {
        List<SymbolId> overrides = s.kind() == SymbolKind.METHOD
                ? facts.overrides(commit, s.id()).stream()
                        .filter(ExportIds::portable)
                        .sorted()
                        .toList()
                : List.of();
        Optional<Integer> parameters = s.kind() == SymbolKind.METHOD || s.kind() == SymbolKind.CONSTRUCTOR
                ? ExportIds.parameterCount(s.id())
                : Optional.empty();
        return new Symbol(
                s.id(),
                s.kind(),
                s.name(),
                s.location().path(),
                s.location().lines(),
                s.enclosing().filter(ExportIds::portable),
                overrides,
                parameters,
                new TreeSet<>(s.modifiers()).stream().toList());
    }

    private static Resolution resolution(Confidence confidence) {
        return switch (confidence) {
            case RESOLVED -> Resolution.RESOLVED;
            case DISPATCH -> Resolution.DISPATCH;
            case NAME -> Resolution.NAME;
        };
    }

    private static Map<SymbolId, List<ReferenceFact>> byFrom(List<ReferenceFact> refs) {
        Map<SymbolId, List<ReferenceFact>> byFrom = new HashMap<>();
        for (ReferenceFact ref : refs) {
            byFrom.computeIfAbsent(ref.from(), k -> new ArrayList<>()).add(ref);
        }
        return byFrom;
    }

    /**
     * The id map: every type, method, constructor and field under the scope that an overlay entry can name, grouped
     * by name, file and kind. Lambdas, anonymous and local types and their members, and initialisers are left out.
     */
    public IdsDocument ids(Instant generatedAt) {
        List<SymbolFact> declared = declared();
        Set<String> anonymous = new HashSet<>();
        for (SymbolFact s : declared) {
            if (s.kind() == SymbolKind.ANONYMOUS_CLASS) {
                anonymous.add(s.id().value());
            }
        }
        Map<Key, Set<SymbolId>> grouped = new TreeMap<>();
        for (SymbolFact s : declared) {
            if (s.kind() == SymbolKind.LAMBDA
                    || s.kind() == SymbolKind.ANONYMOUS_CLASS
                    || !ExportIds.portable(s.id())
                    || anonymous.contains(s.id().typeName())) {
                continue;
            }
            ExportIds.overlayName(s.id())
                    .ifPresent(name -> grouped.computeIfAbsent(
                                    new Key(s.location().path(), name, s.kind()), k -> new TreeSet<>())
                            .add(s.id()));
        }
        List<IdsDocument.Entry> entries = new ArrayList<>(grouped.size());
        grouped.forEach(
                (key, ids) -> entries.add(new IdsDocument.Entry(key.name(), key.file(), key.kind(), List.copyOf(ids))));
        return new IdsDocument(commit, scope, generatedAt, entries);
    }

    /** An id map row's key, ordered by file, name and kind. */
    private record Key(RepoPath file, String name, SymbolKind kind) implements Comparable<Key> {
        private static final Comparator<Key> ORDER =
                Comparator.comparing(Key::file).thenComparing(Key::name).thenComparing(Key::kind);

        @Override
        public int compareTo(Key other) {
            return ORDER.compare(this, other);
        }
    }

    /**
     * Dispatch expansion as the caller search does it (GRF-1): a call to an indexed method is a possible call to every
     * indexed method overriding it, transitively. A call to a library method is not expanded. Memoised per target.
     */
    private static final class Dispatch {
        private final CallGraph graph;
        private final Map<SymbolId, List<SymbolId>> memo = new HashMap<>();

        Dispatch(CallGraph graph) {
            this.graph = graph;
        }

        List<SymbolId> overridesOf(SymbolId target) {
            List<SymbolId> known = memo.get(target);
            if (known != null) {
                return known;
            }
            List<SymbolId> found = graph.symbol(target).isPresent()
                    ? graph.descendants(target).stream()
                            .filter(ExportIds::portable)
                            .sorted()
                            .toList()
                    : List.of();
            memo.put(target, found);
            return found;
        }
    }

    /**
     * The fetchers IDX-2 recorded as registered through a wrapper ({@code detail.wrapper}, GRF-2), by the file and
     * the fetcher they were registered at. An edge to such a fetcher is a wrapper edge when the same symbol references
     * the wrapper in that file, at or after the registration's line ({@code detail.at}) and at or before the edge's.
     */
    private record Wrappers(Map<RepoPath, Map<SymbolId, List<Registration>>> byFile) {
        record Registration(SymbolId wrapper, int line) {}

        static Wrappers of(List<EntryPointFact> entryPoints) {
            Map<RepoPath, Map<SymbolId, List<Registration>>> byFile = new HashMap<>();
            for (EntryPointFact e : entryPoints) {
                String wrapper = e.detail().get(WRAPPER);
                String at = e.detail().get(AT);
                if (wrapper == null || at == null) {
                    continue;
                }
                Optional<SymbolId> wrapperId = id(wrapper);
                int colon = at.lastIndexOf(':');
                if (wrapperId.isEmpty() || colon < 1) {
                    continue;
                }
                Optional<RepoPath> path = path(at.substring(0, colon));
                Optional<Integer> line = line(at.substring(colon + 1));
                if (path.isEmpty() || line.isEmpty()) {
                    continue;
                }
                byFile.computeIfAbsent(path.get(), p -> new HashMap<>())
                        .computeIfAbsent(e.symbol(), s -> new ArrayList<>())
                        .add(new Registration(wrapperId.get(), line.get()));
            }
            return new Wrappers(byFile);
        }

        boolean in(RepoPath file) {
            return byFile.containsKey(file);
        }

        /** The wrapper {@code ref} passes its target through, given the other references of its source. */
        Optional<SymbolId> wrapperOf(ReferenceFact ref, List<ReferenceFact> fromSameSource) {
            List<Registration> registrations =
                    byFile.getOrDefault(ref.path(), Map.of()).getOrDefault(ref.target(), List.of());
            for (Registration registration : registrations) {
                boolean through = fromSameSource.stream()
                        .anyMatch(other -> other.target().equals(registration.wrapper())
                                && other.line() >= registration.line()
                                && other.line() <= ref.line());
                if (through) {
                    return Optional.of(registration.wrapper());
                }
            }
            return Optional.empty();
        }

        private static Optional<SymbolId> id(String value) {
            if (value.isBlank() || value.chars().anyMatch(Character::isWhitespace)) {
                return Optional.empty();
            }
            SymbolId id = SymbolId.of(value);
            return ExportIds.portable(id) ? Optional.of(id) : Optional.empty();
        }

        private static Optional<RepoPath> path(String value) {
            try {
                return Optional.of(RepoPath.of(value));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }

        private static Optional<Integer> line(String value) {
            try {
                int line = Integer.parseInt(value);
                return line >= 1 ? Optional.of(line) : Optional.empty();
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        }
    }
}
