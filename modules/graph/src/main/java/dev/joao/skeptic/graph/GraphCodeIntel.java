package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CalleeResult;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.Hover;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.OverrideResult;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.ReferenceResult;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.code.TestAnnotations;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.graph.internal.diff.EdgeDiff;
import dev.joao.skeptic.graph.internal.paths.CrossCuttingSymbols;
import dev.joao.skeptic.graph.internal.paths.EntryPaths;
import dev.joao.skeptic.graph.internal.query.CallGraph;
import dev.joao.skeptic.graph.internal.query.CallerSearch;
import dev.joao.skeptic.graph.internal.query.Deadline;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * {@link CodeIntel} computed from {@link CodeFacts} on each call (DESIGN §9.4). Thread-safe if the facts are. Each
 * query runs inside one {@link CodeFacts#snapshot}, so a re-index swapped in or a commit pruned while it runs can't
 * make it read half a commit. The only state is two small caches, both checked against the commits' status (which
 * names the index run) on every use: the entry points of recent {@code READY} commits, and the last whole-commit
 * diff of recent (base, head) pairs. {@link #reading} gives a view over a snapshot's facts that shares them.
 *
 * <ul>
 *   <li><b>Definition and hover</b> follow the reference under the cursor, or else take the innermost declaration
 *       around it when the cursor is on its name. Elsewhere in a body there is none. A reference whose target is not
 *       in the index (a JDK or library symbol, or an unresolved type) has no definition: it is not replaced by the
 *       declaration around it.
 *   <li><b>Entry points</b> are the index's. When it recorded no {@code TEST} entry points, methods with a test
 *       annotation count as them, and path results say so.
 *   <li><b>Callers</b> follow calls, super calls, constructor calls and method references. A call to {@code T.m}
 *       is also a possible call to every indexed override of {@code m} below {@code T}, with {@code via = T.m}
 *       and confidence {@code DISPATCH}, or {@code NAME} when the call itself was matched by name. A super call is
 *       bound statically and never expanded. A lambda's or anonymous class's caller is also its enclosing method,
 *       at the same depth. Entry points end the search.
 *   <li><b>Callees</b> are the call, method reference and containment references of the symbol itself, as the
 *       source states them, without dispatch expansion. An anonymous class it creates is listed as the class's
 *       methods, so the tree goes on through them. Targets outside the index are listed as they are.
 *   <li><b>Overrides</b> are transitive in both directions and list only indexed methods.
 * </ul>
 *
 * <p>Depth is clamped to {@link GraphLimits#maxDepth()} and every list to {@link GraphLimits#maxResults()}. The
 * limits bound the work as well as the output, and every {@code search} method and {@link #graphDiff} say when they
 * cut an answer short. A depth below 1 gives no callers. A path depth of 0 gives only the symbol's own entry points,
 * with no steps.
 */
public final class GraphCodeIntel implements CodeIntel {
    /** Commits whose entry points are kept. */
    private static final int CACHED_COMMITS = 16;

    /** (base, head) pairs whose last whole-commit diff is kept. */
    private static final int CACHED_DIFFS = 8;

    /** Locks that make parallel first calls of one whole-commit diff compute it once (F18-4). */
    private static final int DIFF_LOCKS = 16;

    private final CodeFacts facts;
    private final GraphLimits limits;
    private final Caches caches;

    public GraphCodeIntel(CodeFacts facts) {
        this(facts, GraphLimits.DEFAULT);
    }

    public GraphCodeIntel(CodeFacts facts, GraphLimits limits) {
        this(facts, limits, new Caches());
    }

    private GraphCodeIntel(CodeFacts facts, GraphLimits limits, Caches caches) {
        this.facts = facts;
        this.limits = limits;
        this.caches = caches;
    }

    /** The caches every view of one instance shares ({@link #reading}). */
    private static final class Caches {
        final Map<CommitSha, EntryPoints> entryPoints = lru(CACHED_COMMITS);
        final Map<DiffKey, KeptDiff> diffs = lru(CACHED_DIFFS);
        final ReentrantLock[] diffLocks = new ReentrantLock[DIFF_LOCKS];

        Caches() {
            for (int i = 0; i < diffLocks.length; i++) {
                diffLocks[i] = new ReentrantLock();
            }
        }

        ReentrantLock lockFor(DiffKey key) {
            return diffLocks[Math.floorMod(key.hashCode(), diffLocks.length)];
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>Inside a {@link CodeFacts#snapshot}, the facts it hands over join it, so every query of the returned instance
     * reads that one snapshot on its one connection, never another.
     */
    @Override
    public CodeIntel reading(CodeFacts facts) {
        return new GraphCodeIntel(facts, limits, caches);
    }

    private static <K, V> Map<K, V> lru(int capacity) {
        return new LinkedHashMap<>(capacity, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > capacity;
            }
        };
    }

    @Override
    public Optional<SymbolFact> definition(CommitSha commit, RepoPath path, int line, int column) {
        return facts.snapshot(f -> definition(f, commit, path, line, column));
    }

    private static Optional<SymbolFact> definition(CodeFacts f, CommitSha commit, RepoPath path, int line, int column) {
        return at(f, commit, path, line, column)
                .flatMap(found ->
                        found.declaration().or(() -> found.reference().flatMap(r -> f.symbol(commit, r.target()))));
    }

    /** What a position is on: a reference, else a declaration's name. */
    private record At(Optional<ReferenceFact> reference, Optional<SymbolFact> declaration) {
        Optional<SymbolId> target() {
            return reference.map(ReferenceFact::target).or(() -> declaration.map(SymbolFact::id));
        }
    }

    /**
     * The reference or declaration name at the position. Ranges end exclusive and the editor sends its caret as it is,
     * so a caret just after a name, where a double-click leaves it, is on that name when nothing starts there, as
     * IntelliJ takes it (wave M3b review, N20-4).
     */
    private static Optional<At> at(CodeFacts f, CommitSha commit, RepoPath path, int line, int column) {
        Optional<ReferenceFact> reference = f.referenceAt(commit, path, line, column);
        if (reference.isPresent()) {
            return Optional.of(new At(reference, Optional.empty()));
        }
        Optional<SymbolFact> declared = declaredAt(f, commit, path, line, column);
        if (declared.isPresent()) {
            return Optional.of(new At(Optional.empty(), declared));
        }
        if (column <= 1) {
            return Optional.empty();
        }
        Optional<ReferenceFact> before = f.referenceAt(commit, path, line, column - 1)
                .filter(r -> r.endLine() == line && r.endColumn() == column);
        if (before.isPresent()) {
            return Optional.of(new At(before, Optional.empty()));
        }
        return f.symbolAt(commit, path, line, column - 1)
                .flatMap(id -> f.symbol(commit, id))
                .filter(s -> s.namePosition().line() == line && s.namePosition().endColumn() == column)
                .map(s -> new At(Optional.empty(), Optional.of(s)));
    }

    /**
     * The innermost declaration around the position, when the position is on its name. Anywhere else in its body (a
     * local, a parameter, a keyword) is not the declaration (APP4-5): IntelliJ goes to the local, so the enclosing
     * method would be a wrong answer, not a near one.
     */
    private static Optional<SymbolFact> declaredAt(CodeFacts f, CommitSha commit, RepoPath path, int line, int column) {
        return f.symbolAt(commit, path, line, column)
                .flatMap(id -> f.symbol(commit, id))
                .filter(s -> onName(s.namePosition(), line, column));
    }

    private static boolean onName(NamePosition name, int line, int column) {
        return name.line() == line && column >= name.column() && column < name.endColumn();
    }

    @Override
    public Optional<SymbolId> target(CommitSha commit, RepoPath path, int line, int column) {
        return facts.snapshot(f -> at(f, commit, path, line, column).flatMap(At::target));
    }

    @Override
    public Optional<Hover> hover(CommitSha commit, RepoPath path, int line, int column) {
        return facts.snapshot(
                f -> definition(f, commit, path, line, column).map(s -> new Hover(s, s.signature(), s.javadoc())));
    }

    @Override
    public ReferenceResult searchReferences(CommitSha commit, SymbolId symbol) {
        return facts.snapshot(f -> {
            // One past the limit, cut in the query, so a hot symbol's references are never all read (F18-4)
            List<ReferenceFact> found = f.referencesTo(commit, symbol, limits.maxResults() + 1);
            return new ReferenceResult(limited(found), cut(found));
        });
    }

    @Override
    public CallerResult searchCallers(CommitSha commit, SymbolId symbol, int depth) {
        return facts.snapshot(f -> {
            CallGraph graph = new CallGraph(f, commit);
            EntryPoints known = entryPoints(f, commit);
            CallerSearch.Result search = CallerSearch.search(
                    graph,
                    symbol,
                    Math.min(depth, limits.maxDepth()),
                    known.symbols(),
                    limits.maxResults(),
                    Deadline.after(limits.maxTime()));
            return new CallerResult(
                    search.sites(),
                    search.truncated() || clamped(graph, depth, search),
                    known.crossCutting().of(symbol));
        });
    }

    @Override
    public CalleeResult searchCallees(CommitSha commit, SymbolId symbol) {
        return facts.snapshot(f -> {
            CallGraph graph = new CallGraph(f, commit);
            List<CallSite> found = f.referencesFrom(commit, symbol).stream()
                    .filter(r -> CallGraph.EDGE_KINDS.contains(r.kind()))
                    .flatMap(r -> callees(graph, symbol, r))
                    .limit(limits.maxResults() + 1L)
                    .toList();
            return new CalleeResult(limited(found), cut(found));
        });
    }

    /** The call site of one reference, or of each method of the anonymous class it creates. */
    private static Stream<CallSite> callees(CallGraph graph, SymbolId symbol, ReferenceFact r) {
        if (r.kind() == ReferenceKind.CONTAINS_CLASS) {
            List<SymbolId> methods = graph.members(r.target()).stream()
                    .filter(m -> m.kind() == SymbolKind.METHOD)
                    .map(SymbolFact::id)
                    .toList();
            if (!methods.isEmpty()) {
                return methods.stream().map(m -> site(symbol, m, r));
            }
        }
        return Stream.of(site(symbol, r.target(), r));
    }

    private static CallSite site(SymbolId caller, SymbolId callee, ReferenceFact r) {
        return new CallSite(caller, callee, r.path(), r.line(), r.kind(), r.confidence(), Optional.empty(), 1);
    }

    @Override
    public OverrideResult searchOverrides(CommitSha commit, SymbolId symbol) {
        return facts.snapshot(f -> {
            CallGraph graph = new CallGraph(f, commit);
            List<SymbolFact> found = Stream.concat(graph.ancestors(symbol).stream(), graph.descendants(symbol).stream())
                    .map(graph::symbol)
                    .flatMap(Optional::stream)
                    .distinct()
                    .limit(limits.maxResults() + 1L)
                    .toList();
            return new OverrideResult(limited(found), cut(found));
        });
    }

    @Override
    public PathResult searchPaths(CommitSha commit, SymbolId symbol, int maxDepth) {
        return facts.snapshot(f -> {
            EntryPoints known = entryPoints(f, commit);
            // A cross-cutting symbol applies to every entry point it wraps: counted, not traced (DESIGN §6.4)
            Optional<CrossCutting> own = known.crossCutting().of(symbol);
            if (maxDepth < 0 || own.isPresent()) {
                return new PathResult(List.of(), false, known.recordedKinds(), known.testsFromAnnotations(), own);
            }
            CallGraph graph = new CallGraph(f, commit);
            // The climb stops at a cross-cutting symbol as at an entry point, so it never goes on through the wiring
            // methods that merely register a wrapper's fetchers
            CallerSearch.Result search = CallerSearch.search(
                    graph,
                    symbol,
                    Math.min(maxDepth, limits.maxDepth()),
                    known.stops(),
                    limits.maxNodes(),
                    Deadline.after(limits.maxTime()));
            PathResult paths = EntryPaths.from(search, known.facts(), limits.maxResults());
            return new PathResult(
                    paths.paths(),
                    paths.truncated() || clamped(graph, maxDepth, search),
                    known.recordedKinds(),
                    known.testsFromAnnotations(),
                    nearestCrossCutting(search, known.crossCutting()));
        });
    }

    /** The cross-cutting symbol the search reached first, by depth, then path and line. */
    private static Optional<CrossCutting> nearestCrossCutting(CallerSearch.Result search, CrossCuttingSymbols known) {
        return search.sites().stream()
                .map(site -> known.of(site.caller()))
                .flatMap(Optional::stream)
                .findFirst();
    }

    /** How long a whole-commit diff cut at its time is answered again, so waiters and repeats don't each redo it. */
    static final Duration CUT_DIFF_KEPT = Duration.ofMinutes(1);

    /**
     * {@inheritDoc}
     *
     * <p>Both commits are read in one snapshot. The last whole-commit diff of each recent pair is kept and answered
     * again while both commits keep the index run it was read from, one cut at its time for {@link #CUT_DIFF_KEPT}.
     * A call that waits for another's diff of the pair waits within its own time and gives up on an interrupt: past
     * its time it answers an empty diff marked {@code truncated} (wave UXa review, F22-5). A caller that opens its own
     * snapshot first should call the root instance once before it, so it waits without holding a reader (F22-4).
     */
    @Override
    public GraphDiff graphDiff(CommitSha base, CommitSha head, Optional<SymbolId> symbol) {
        if (symbol.isPresent()) {
            return facts.snapshot(f -> EdgeDiff.between(
                    f, base, head, symbol, limits.maxResults(), limits.maxEdges(), Deadline.after(limits.maxTime())));
        }
        DiffKey key = new DiffKey(base, head);
        // The call's time starts now and counts its wait for the pair's lock
        Deadline deadline = Deadline.after(limits.maxTime());
        // Parallel first calls of one pair wait for the first to compute it, then answer what it kept (F18-4). Called
        // on the root instance they wait before they open their snapshot, so a waiting call holds no read connection
        // (wave M3b review, NX-1)
        ReentrantLock lock = caches.lockFor(key);
        boolean locked;
        try {
            locked = lock.tryLock(limits.maxTime().toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("The code query was interrupted");
        }
        if (!locked) {
            return new GraphDiff(Set.of(), Set.of(), true, Set.of());
        }
        try {
            return facts.snapshot(f -> {
                Optional<IndexStatus> baseStatus = f.status(base);
                Optional<IndexStatus> headStatus = f.status(head);
                Optional<GraphDiff> kept = keptDiff(key, baseStatus, headStatus);
                if (kept.isPresent()) {
                    return kept.get();
                }
                GraphDiff diff =
                        EdgeDiff.between(f, base, head, symbol, limits.maxResults(), limits.maxEdges(), deadline);
                if (diff.notReady().isEmpty()) {
                    // A diff cut at its time is kept a while only: a later call may have the time to finish it
                    long until = deadline.expired() ? System.nanoTime() + CUT_DIFF_KEPT.toNanos() : Long.MAX_VALUE;
                    synchronized (caches.diffs) {
                        caches.diffs.put(key, new KeptDiff(baseStatus, headStatus, diff, until));
                    }
                }
                return diff;
            });
        } finally {
            lock.unlock();
        }
    }

    /** The kept diff of the pair, if it was read from the runs these statuses name and is still kept. */
    private Optional<GraphDiff> keptDiff(DiffKey key, Optional<IndexStatus> base, Optional<IndexStatus> head) {
        synchronized (caches.diffs) {
            KeptDiff kept = caches.diffs.get(key);
            if (kept != null
                    && kept.base().equals(base)
                    && kept.head().equals(head)
                    && (kept.until() == Long.MAX_VALUE || System.nanoTime() - kept.until() < 0)) {
                return Optional.of(kept.diff());
            }
            return Optional.empty();
        }
    }

    /** The first {@code maxResults} of a list read one item past the limit. */
    private <T> List<T> limited(List<T> found) {
        return found.size() > limits.maxResults() ? found.subList(0, limits.maxResults()) : found;
    }

    /** True when a list read one item past the limit has that item, so the answer is cut. */
    private boolean cut(List<?> found) {
        return found.size() > limits.maxResults();
    }

    /**
     * True when the depth asked for was clamped and a caller at the last depth searched has callers of its own.
     * Checked only for a clamped search, at a cost of one lookup per caller at that depth.
     */
    private boolean clamped(CallGraph graph, int depth, CallerSearch.Result search) {
        int searched = limits.maxDepth();
        return depth > searched
                && search.frontier().stream()
                        .anyMatch(caller -> !graph.callsInto(caller, searched + 1)
                                        .isEmpty()
                                || !graph.containersOf(caller, searched + 1).isEmpty());
    }

    private record DiffKey(CommitSha base, CommitSha head) {}

    /**
     * A whole-commit diff and the statuses of the runs it was read from.
     *
     * @param until on the monotonic clock, when a diff cut at its time stops being answered, else
     *     {@link Long#MAX_VALUE}
     */
    private record KeptDiff(Optional<IndexStatus> base, Optional<IndexStatus> head, GraphDiff diff, long until) {}

    /**
     * A commit's entry points, and their symbols for the searches.
     *
     * @param recordedKinds the kinds the index recorded, before any test found by annotation
     * @param testsFromAnnotations true when the index recorded no test entry points, so annotated test methods were
     *     added as {@code TEST} entry points
     * @param crossCutting the commit's cross-cutting symbols, computed with its entry points
     * @param stops where a path search stops climbing: the entry points and the cross-cutting symbols
     */
    private record EntryPoints(
            Optional<IndexStatus> status,
            List<EntryPointFact> facts,
            Set<SymbolId> symbols,
            Set<EntryPointKind> recordedKinds,
            boolean testsFromAnnotations,
            CrossCuttingSymbols crossCutting,
            Set<SymbolId> stops) {
        static final EntryPoints NONE = new EntryPoints(
                Optional.empty(), List.of(), Set.of(), Set.of(), false, CrossCuttingSymbols.NONE, Set.of());
    }

    /**
     * The entry points of a {@code READY} commit, cached while its status stays the same. A commit that is not
     * ready has no facts, so it has none, and it is never cached. When the index recorded no {@code TEST} entry
     * points, as until IDX-2, the methods with a test annotation are the {@code TEST} entry points, as
     * {@code tests_for} counts them (APP4-2).
     */
    private EntryPoints entryPoints(CodeFacts f, CommitSha commit) {
        Optional<IndexStatus> status = f.status(commit);
        if (status.filter(s -> s.state() == IndexStatus.State.READY).isEmpty()) {
            return EntryPoints.NONE;
        }
        synchronized (caches.entryPoints) {
            EntryPoints cached = caches.entryPoints.get(commit);
            if (cached != null && cached.status().equals(status)) {
                return cached;
            }
        }
        List<EntryPointFact> recorded = f.entryPoints(commit);
        Set<EntryPointKind> kinds = recorded.stream()
                .map(EntryPointFact::kind)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(EntryPointKind.class)));
        boolean byAnnotation = !kinds.contains(EntryPointKind.TEST);
        List<EntryPointFact> list = recorded;
        if (byAnnotation) {
            list = new ArrayList<>(recorded);
            for (SymbolFact test : f.methodsAnnotated(commit, TestAnnotations.NAMES)) {
                list.add(annotatedTest(test));
            }
        }
        Set<SymbolId> symbols = list.stream().map(EntryPointFact::symbol).collect(Collectors.toUnmodifiableSet());
        CrossCuttingSymbols crossCutting = CrossCuttingSymbols.of(new CallGraph(f, commit), recorded);
        Set<SymbolId> stops = crossCutting.symbols().isEmpty()
                ? symbols
                : Stream.concat(symbols.stream(), crossCutting.symbols().stream())
                        .collect(Collectors.toUnmodifiableSet());
        EntryPoints loaded =
                new EntryPoints(status, List.copyOf(list), symbols, kinds, byAnnotation, crossCutting, stops);
        synchronized (caches.entryPoints) {
            caches.entryPoints.put(commit, loaded);
        }
        return loaded;
    }

    /** A {@code TEST} entry point for a method found by its test annotation, named {@code Test Type#method}. */
    private static EntryPointFact annotatedTest(SymbolFact test) {
        String type = test.id().typeName();
        String simple = type.substring(type.lastIndexOf('.') + 1);
        return new EntryPointFact(
                test.id(), EntryPointKind.TEST, "Test " + simple + "#" + test.name(), false, EntryPaths.BY_ANNOTATION);
    }
}
