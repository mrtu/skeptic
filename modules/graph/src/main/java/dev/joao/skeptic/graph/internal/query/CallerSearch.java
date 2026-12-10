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
 *   <li>The search keeps at most {@code maxCallers} callers and stops as soon as one more would not fit, so the
 *       cap bounds the calls made to the facts as well as the output. It then reports that it was truncated.
 *   <li>An interrupt stops the search with a {@link java.util.concurrent.CancellationException} before the next
 *       symbol is searched. A {@link Deadline} that passes stops it too, truncated (wave M3b review, N20-2).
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
     * @param truncated true when the search stopped at its caller limit with more callers left
     * @param frontier the callers found at the last depth searched, not yet searched themselves
     */
    public record Result(SymbolId target, List<CallSite> sites, boolean truncated, List<SymbolId> frontier) {
        public Result {
            sites = List.copyOf(sites);
            frontier = List.copyOf(frontier);
        }
    }

    public static Result search(
            CallGraph graph, SymbolId target, int depth, Set<SymbolId> entryPoints, int maxCallers) {
        return search(graph, target, depth, entryPoints, maxCallers, Deadline.NONE);
    }

    /** {@link #search(CallGraph, SymbolId, int, Set, int)} that stops, truncated, once {@code deadline} passes. */
    public static Result search(
            CallGraph graph, SymbolId target, int depth, Set<SymbolId> entryPoints, int maxCallers, Deadline deadline) {
        Map<SymbolId, CallSite> found = new LinkedHashMap<>();
        Set<SymbolId> searched = new HashSet<>(Set.of(target));
        List<SymbolId> frontier = List.of(target);
        for (int d = 1; d <= depth && !frontier.isEmpty(); d++) {
            Level level = new Level(found, maxCallers - found.size());
            for (SymbolId node : frontier) {
                if (deadline.passed()) {
                    level.truncated = true;
                    break;
                }
                if (!level.offerAll(graph.callsInto(node, d))) {
                    break;
                }
            }
            if (d == 1 && !level.truncated) {
                level.offerAll(graph.containersOf(target, d));
            }
            if (!level.truncated) {
                closeOverContainers(graph, level, entryPoints, d, deadline);
            }

            List<SymbolId> next = new ArrayList<>();
            for (CallSite site : level.sites.values().stream().sorted(ORDER).toList()) {
                found.put(site.caller(), site);
                if (!entryPoints.contains(site.caller()) && searched.add(site.caller())) {
                    next.add(site.caller());
                }
            }
            if (level.truncated) {
                return new Result(target, List.copyOf(found.values()), true, List.of());
            }
            frontier = next;
        }
        return new Result(target, List.copyOf(found.values()), false, frontier);
    }

    /** Adds the containers of every caller in {@code level}, transitively, at the same depth, within its room. */
    private static void closeOverContainers(
            CallGraph graph, Level level, Set<SymbolId> entryPoints, int depth, Deadline deadline) {
        Deque<SymbolId> work =
                new ArrayDeque<>(level.sites.keySet().stream().sorted().toList());
        Set<SymbolId> closed = new HashSet<>();
        while (!work.isEmpty()) {
            if (deadline.passed()) {
                level.truncated = true;
                return;
            }
            SymbolId caller = work.removeFirst();
            if (entryPoints.contains(caller) || !closed.add(caller)) {
                continue;
            }
            for (CallSite site : graph.containersOf(caller, depth)) {
                boolean known = level.sites.containsKey(site.caller());
                if (!level.offer(site)) {
                    return;
                }
                if (!known && level.sites.containsKey(site.caller())) {
                    work.addLast(site.caller());
                }
            }
        }
    }

    /** The callers found at one depth, at most {@code room} of them. */
    private static final class Level {
        final Map<SymbolId, CallSite> sites = new HashMap<>();
        final Map<SymbolId, CallSite> found;
        final int room;
        boolean truncated;

        Level(Map<SymbolId, CallSite> found, int room) {
            this.found = found;
            this.room = room;
        }

        /**
         * Offers every site, keeping the best site per caller. A new caller beyond the room marks the level
         * truncated, and the rest of the list only improves callers already kept. Returns false when truncated.
         */
        boolean offerAll(List<CallSite> candidates) {
            for (CallSite site : candidates) {
                offer(site);
            }
            return !truncated;
        }

        /** Keeps {@code site} if its caller is new and fits, or if it beats the caller's site. False when full. */
        boolean offer(CallSite site) {
            if (found.containsKey(site.caller())) {
                return !truncated;
            }
            CallSite current = sites.get(site.caller());
            if (current != null) {
                if (PREFERENCE.compare(site, current) < 0) {
                    sites.put(site.caller(), site);
                }
                return !truncated;
            }
            if (sites.size() >= room) {
                truncated = true;
                return false;
            }
            sites.put(site.caller(), site);
            return true;
        }
    }
}
