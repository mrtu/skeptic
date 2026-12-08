package dev.joao.skeptic.graph.internal.query;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Breadth-first search up the call graph from one symbol (DESIGN §9.4).
 *
 * <ul>
 *   <li>Level {@code d} holds the callers of level {@code d - 1}, through call and dispatch edges, then the
 *       containers of those callers at the same level, since a lambda runs on behalf of its enclosing method.
 *   <li>Each caller is kept once, at its smallest depth. Among its call sites at that depth the most certain
 *       wins, then the first by path and line.
 *   <li>Entry points are kept but not searched further. Every other symbol is searched at most once, so cycles
 *       end.
 *   <li>The search stops after {@code maxCallers} callers, and reports that it was truncated.
 * </ul>
 */
public final class CallerSearch {
    /** Most certain first, then by position, so the choice among equal call sites is stable. */
    private static final Comparator<CallSite> PREFERENCE = Comparator.comparing(CallSite::confidence)
            .thenComparing(CallSite::path)
            .thenComparingInt(CallSite::line)
            .thenComparing(CallSite::kind)
            .thenComparing(CallSite::callee)
            .thenComparing(s -> s.via().map(SymbolId::value).orElse(""));

    /** Output order within one depth. */
    private static final Comparator<CallSite> ORDER = Comparator.comparing(CallSite::path)
            .thenComparingInt(CallSite::line)
            .thenComparing(CallSite::caller);

    private CallerSearch() {}

    /**
     * The outcome of a search.
     *
     * @param sites one call site per caller, by depth, then path, line and caller
     * @param truncated true when the search stopped at its caller limit
     */
    public record Result(SymbolId target, List<CallSite> sites, boolean truncated) {
        public Result {
            sites = List.copyOf(sites);
        }
    }

    public static Result search(
            CallGraph graph, SymbolId target, int depth, Set<SymbolId> entryPoints, int maxCallers) {
        Map<SymbolId, CallSite> found = new LinkedHashMap<>();
        Set<SymbolId> searched = new HashSet<>(Set.of(target));
        List<SymbolId> frontier = List.of(target);
        for (int d = 1; d <= depth && !frontier.isEmpty(); d++) {
            Map<SymbolId, CallSite> level = new HashMap<>();
            for (SymbolId node : frontier) {
                for (CallSite site : graph.callsInto(node, d)) {
                    offer(level, found, site);
                }
            }
            if (d == 1) {
                for (CallSite site : graph.containersOf(target, d)) {
                    offer(level, found, site);
                }
            }
            closeOverContainers(graph, level, found, entryPoints, d);

            List<CallSite> ordered = level.values().stream().sorted(ORDER).toList();
            List<SymbolId> next = new ArrayList<>();
            for (CallSite site : ordered) {
                if (found.size() >= maxCallers) {
                    return new Result(target, List.copyOf(found.values()), true);
                }
                found.put(site.caller(), site);
                if (!entryPoints.contains(site.caller()) && searched.add(site.caller())) {
                    next.add(site.caller());
                }
            }
            frontier = next;
        }
        return new Result(target, List.copyOf(found.values()), false);
    }

    /** Adds the containers of every caller in {@code level}, transitively, at the same depth. */
    private static void closeOverContainers(
            CallGraph graph,
            Map<SymbolId, CallSite> level,
            Map<SymbolId, CallSite> found,
            Set<SymbolId> entryPoints,
            int depth) {
        Deque<SymbolId> work = new ArrayDeque<>(level.keySet().stream().sorted().toList());
        Set<SymbolId> closed = new HashSet<>();
        while (!work.isEmpty()) {
            SymbolId caller = work.removeFirst();
            if (entryPoints.contains(caller) || !closed.add(caller)) {
                continue;
            }
            for (CallSite site : graph.containersOf(caller, depth)) {
                if (offer(level, found, site)) {
                    work.addLast(site.caller());
                }
            }
        }
    }

    /** Keeps {@code site} if its caller is new, or if it beats the caller's site at this level. */
    private static boolean offer(Map<SymbolId, CallSite> level, Map<SymbolId, CallSite> found, CallSite site) {
        if (found.containsKey(site.caller())) {
            return false;
        }
        CallSite current = level.get(site.caller());
        if (current == null) {
            level.put(site.caller(), site);
            return true;
        }
        if (PREFERENCE.compare(site, current) < 0) {
            level.put(site.caller(), site);
        }
        return false;
    }
}
