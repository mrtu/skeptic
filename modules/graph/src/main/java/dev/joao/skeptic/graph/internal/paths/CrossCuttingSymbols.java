package dev.joao.skeptic.graph.internal.paths;

import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.graph.internal.query.CallGraph;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * The cross-cutting symbols of one commit (DESIGN §6.4, §9.5), computed once per {@code READY} commit beside its entry
 * points:
 *
 * <ul>
 *   <li>a method named by any entry point's {@code detail.wrapper} (IDX-2's convention for GraphQL wrappers such as
 *       {@code CommonFetchers#sync}), wrapping the entry points that name it,
 *   <li>an entry point marked {@code crossCutting} (servlet filters, error handlers), applying to every REST and
 *       GraphQL entry point since URL patterns and exception types are not modelled,
 *   <li>a lambda inside one of those, or a method of an anonymous class created inside one, transitively, which
 *       carries the marker of the method around it.
 * </ul>
 *
 * Reading them costs one {@code referencesFrom} per wrapper, filter or handler and per lambda or anonymous class method
 * inside one, so a commit with no cross-cutting entry points and no wrappers reads nothing.
 */
public final class CrossCuttingSymbols {
    /** The detail key naming the GraphQL wrapper of a fetcher's entry point (IDX-2). */
    public static final String WRAPPER = "wrapper";

    /** The most lambdas and anonymous class methods read inside all roots, so a hostile index can't make it long. */
    static final int MAX_CONTAINED = 10_000;

    /** No cross-cutting symbols. */
    public static final CrossCuttingSymbols NONE = new CrossCuttingSymbols(Map.of());

    private static final Set<EntryPointKind> REQUESTS = EnumSet.of(
            EntryPointKind.REST,
            EntryPointKind.GRAPHQL_QUERY,
            EntryPointKind.GRAPHQL_MUTATION,
            EntryPointKind.GRAPHQL_FIELD);

    private static final Comparator<EntryPointFact> BY_NAME = Comparator.comparing(EntryPointFact::displayName)
            .thenComparing(EntryPointFact::symbol)
            .thenComparing(e -> e.kind().name());

    private final Map<SymbolId, CrossCutting> bySymbol;

    private CrossCuttingSymbols(Map<SymbolId, CrossCutting> bySymbol) {
        this.bySymbol = Map.copyOf(bySymbol);
    }

    /** The marker of {@code symbol} when it is cross-cutting, naming the wrapper, filter or handler around it. */
    public Optional<CrossCutting> of(SymbolId symbol) {
        return Optional.ofNullable(bySymbol.get(symbol));
    }

    /** Every cross-cutting symbol, lambdas and anonymous class methods inside one included. */
    public Set<SymbolId> symbols() {
        return bySymbol.keySet();
    }

    /** The cross-cutting symbols among {@code entryPoints}, and the lambdas and anonymous classes inside them. */
    public static CrossCuttingSymbols of(CallGraph graph, List<EntryPointFact> entryPoints) {
        Map<SymbolId, CrossCutting> roots = new LinkedHashMap<>();
        Map<SymbolId, List<EntryPointFact>> wrapped = new TreeMap<>();
        for (EntryPointFact entry : entryPoints) {
            wrapperOf(entry)
                    .ifPresent(w ->
                            wrapped.computeIfAbsent(w, k -> new ArrayList<>()).add(entry));
        }
        for (Map.Entry<SymbolId, List<EntryPointFact>> byWrapper : wrapped.entrySet()) {
            SymbolId wrapper = byWrapper.getKey();
            List<EntryPointFact> entries =
                    byWrapper.getValue().stream().distinct().toList();
            roots.put(
                    wrapper,
                    marker(
                            wrapper,
                            CrossCutting.Kind.GRAPHQL_WRAPPER,
                            entries,
                            "Cross-cutting wrapper: a change to it affects every entry point it wraps ("
                                    + entries.size() + "), so it is not traced through the wiring that registers it."));
        }
        List<EntryPointFact> requests = entryPoints.stream()
                .filter(e -> REQUESTS.contains(e.kind()) && !e.crossCutting())
                .distinct()
                .toList();
        entryPoints.stream()
                .filter(EntryPointFact::crossCutting)
                .sorted(Comparator.comparing(EntryPointFact::symbol))
                .forEach(e -> roots.computeIfAbsent(e.symbol(), s -> requestMarker(s, e.kind(), requests)));

        Map<SymbolId, CrossCutting> all = new LinkedHashMap<>(roots);
        int[] budget = {MAX_CONTAINED};
        roots.forEach((root, marker) -> contained(graph, root, marker, all, budget));
        return new CrossCuttingSymbols(all);
    }

    /** The wrapper an entry point names in its detail, when it names a well-formed id. */
    private static Optional<SymbolId> wrapperOf(EntryPointFact entry) {
        String value = entry.detail().get(WRAPPER);
        if (value == null || value.isBlank() || value.chars().anyMatch(Character::isWhitespace)) {
            return Optional.empty();
        }
        return Optional.of(SymbolId.of(value));
    }

    /** A filter, an error handler or another cross-cutting entry point: it applies to every matching request. */
    private static CrossCutting requestMarker(SymbolId symbol, EntryPointKind kind, List<EntryPointFact> requests) {
        CrossCutting.Kind marked = switch (kind) {
            case SERVLET_FILTER -> CrossCutting.Kind.SERVLET_FILTER;
            case ERROR_HANDLER -> CrossCutting.Kind.ERROR_HANDLER;
            default -> CrossCutting.Kind.OTHER;
        };
        String what = switch (marked) {
            case SERVLET_FILTER -> "Cross-cutting filter: it runs on every matching request.";
            case ERROR_HANDLER -> "Cross-cutting error handler: it handles the errors of every matching request.";
            default -> "Cross-cutting entry point: it applies to every matching request.";
        };
        return marker(
                symbol,
                marked,
                requests,
                what + " URL patterns are not modelled, so it counts every REST and GraphQL entry point ("
                        + requests.size() + ").");
    }

    private static CrossCutting marker(
            SymbolId symbol, CrossCutting.Kind kind, List<EntryPointFact> entries, String note) {
        Set<EntryPointKind> kinds = entries.stream()
                .map(EntryPointFact::kind)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(EntryPointKind.class)));
        List<EntryPointFact> sample =
                entries.stream().sorted(BY_NAME).limit(CrossCutting.SAMPLE).toList();
        return new CrossCutting(symbol, kind, entries.size(), kinds, sample, note);
    }

    /**
     * Adds the lambdas inside {@code root} and the methods of anonymous classes created inside it, transitively, each
     * with the root's marker. A symbol already cross-cutting keeps its own.
     */
    private static void contained(
            CallGraph graph, SymbolId root, CrossCutting marker, Map<SymbolId, CrossCutting> all, int[] budget) {
        Deque<SymbolId> work = new ArrayDeque<>(List.of(root));
        while (!work.isEmpty() && budget[0] > 0) {
            SymbolId node = work.removeFirst();
            for (ReferenceFact ref : graph.facts().referencesFrom(graph.commit(), node)) {
                if (ref.kind() == ReferenceKind.CONTAINS_LAMBDA) {
                    add(ref.target(), marker, all, work, budget);
                } else if (ref.kind() == ReferenceKind.CONTAINS_CLASS) {
                    for (SymbolFact member : graph.members(ref.target())) {
                        if (member.kind() == SymbolKind.METHOD) {
                            add(member.id(), marker, all, work, budget);
                        }
                    }
                }
            }
        }
    }

    private static void add(
            SymbolId symbol, CrossCutting marker, Map<SymbolId, CrossCutting> all, Deque<SymbolId> work, int[] budget) {
        if (budget[0] > 0 && !all.containsKey(symbol)) {
            all.put(symbol, marker);
            budget[0]--;
            work.addLast(symbol);
        }
    }
}
