package dev.joao.skeptic.analyse.impact;

import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.changes.ChangedSymbol;
import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CalleeResult;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Computes the impact of each changed symbol (DESIGN §6.4) from the index, in one snapshot, with no side effects.
 *
 * <p>A symbol is searched at the head, or at the merge-base when it was removed. When that side's index is not ready,
 * every answer is {@link Coverage#INDEX_NOT_READY}. A search cut at a limit is {@link Coverage#TRUNCATED}, and an
 * index that records no test entry points gives tests as {@link Coverage#NOT_RECORDED}. Overlay notes are read when an
 * overlay is given.
 */
public final class ImpactAnalyser {
    /** How deep callers and entry point paths are searched (DESIGN §6.4). */
    public static final int DEPTH = 8;

    /** The most changed symbols searched by default. */
    public static final int MAX_SYMBOLS = 500;

    private static final Comparator<Edge> EDGE_ORDER =
            Comparator.comparing((Edge e) -> e.from()).thenComparing(Edge::to).thenComparing(Edge::kind);

    private final int maxSymbols;

    /** Searches at most {@link #MAX_SYMBOLS} symbols. */
    public ImpactAnalyser() {
        this(MAX_SYMBOLS);
    }

    /** Searches at most {@code maxSymbols} symbols, the rest given as {@link Coverage#NOT_SEARCHED}. */
    public ImpactAnalyser(int maxSymbols) {
        if (maxSymbols < 0) {
            throw new IllegalArgumentException("maxSymbols must not be negative: " + maxSymbols);
        }
        this.maxSymbols = maxSymbols;
    }

    /** The most symbols one analysis searches. */
    public int maxSymbols() {
        return maxSymbols;
    }

    /**
     * The impact of every symbol of the change set.
     *
     * @param changes ANA-1's change set
     * @param facts the index
     * @param intel the call-graph queries, read over {@code facts}' snapshot
     * @param overlay the overlay, when one is configured
     * @throws IndexBusyException when the index has no reader free in time
     */
    public ImpactReport analyse(ChangeSet changes, CodeFacts facts, CodeIntel intel, Optional<OverlayQuery> overlay) {
        return facts.snapshot(snapshot -> {
            CodeIntel reading = intel.reading(snapshot);
            IndexAvailability base = IndexAvailability.of(snapshot.status(changes.base()));
            IndexAvailability head = IndexAvailability.of(snapshot.status(changes.head()));
            List<String> notes = new ArrayList<>();
            if (!changes.symbolsAvailable()) {
                notes.add("changed symbols unknown: the merge-base index is " + base + " and the head index is "
                        + head + " (when the changes were computed: " + changes.baseIndex() + ", "
                        + changes.headIndex() + ")");
                return new ImpactReport(changes.base(), changes.head(), base, head, false, List.of(), notes);
            }
            List<SymbolImpact> impacts = new ArrayList<>();
            List<ChangedSymbol> symbols = changes.symbols();
            for (int i = 0; i < symbols.size(); i++) {
                ChangedSymbol symbol = symbols.get(i);
                impacts.add(
                        i < maxSymbols
                                ? impact(symbol, changes, base, head, reading, overlay)
                                : notSearched(symbol, changes));
            }
            if (symbols.size() > maxSymbols) {
                notes.add("impact searched for the first " + maxSymbols + " of " + symbols.size() + " changed symbols");
            }
            if (!changes.symbolsComplete()) {
                notes.add("some files' symbols are unknown: an index side skipped files, so their changes are not"
                        + " listed");
            }
            return new ImpactReport(changes.base(), changes.head(), base, head, true, impacts, notes);
        });
    }

    private static SymbolImpact impact(
            ChangedSymbol symbol,
            ChangeSet changes,
            IndexAvailability base,
            IndexAvailability head,
            CodeIntel intel,
            Optional<OverlayQuery> overlay) {
        boolean atHead = symbol.headId().isPresent();
        CommitSha side = atHead ? changes.head() : changes.base();
        SymbolId id = symbol.id();
        List<OverlayNote> notes = overlay.map(o -> o.forSymbol(id, side)).orElse(List.of());
        EdgeChanges diff = graphDiff(symbol, changes, base, head, intel);
        if ((atHead ? head : base) != IndexAvailability.READY) {
            Answer<CallSite> noSites = Answer.none(Coverage.INDEX_NOT_READY);
            Answer<EntryPath> noPaths = Answer.none(Coverage.INDEX_NOT_READY);
            return new SymbolImpact(
                    symbol,
                    side,
                    noSites,
                    noPaths,
                    noSites,
                    diff.added(),
                    diff.removed(),
                    noPaths,
                    notes,
                    Optional.empty());
        }
        CallerResult callers = intel.searchCallers(side, id, DEPTH);
        PathResult paths = intel.searchPaths(side, id, DEPTH);
        CalleeResult callees = intel.searchCallees(side, id);

        List<EntryPath> entries = new ArrayList<>();
        List<EntryPath> tests = new ArrayList<>();
        for (EntryPath p : paths.paths()) {
            (p.entryPoint().kind() == EntryPointKind.TEST ? tests : entries).add(p);
        }
        Coverage entryCoverage = paths.truncated()
                ? Coverage.TRUNCATED
                : paths.onlyMainRecorded() ? Coverage.NOT_RECORDED : Coverage.COMPLETE;
        Coverage testCoverage = !paths.recordedKinds().contains(EntryPointKind.TEST) && !paths.testsFromAnnotations()
                ? Coverage.NOT_RECORDED
                : paths.truncated() ? Coverage.TRUNCATED : Coverage.COMPLETE;

        Optional<CrossCuttingReach> crossCutting = crossCutting(id, callers, paths);
        return new SymbolImpact(
                symbol,
                side,
                new Answer<>(callers.sites(), callers.truncated() ? Coverage.TRUNCATED : Coverage.COMPLETE),
                new Answer<>(entries, entryCoverage),
                new Answer<>(callees.sites(), callees.truncated() ? Coverage.TRUNCATED : Coverage.COMPLETE),
                diff.added(),
                diff.removed(),
                new Answer<>(tests, testCoverage),
                notes,
                crossCutting);
    }

    /**
     * The marker of the symbol itself, from its paths or its callers, else the one its path search climbed into, with
     * the calls from that marker's symbol down to this one when the callers search holds them.
     */
    private static Optional<CrossCuttingReach> crossCutting(SymbolId id, CallerResult callers, PathResult paths) {
        Optional<CrossCutting> marker = paths.crossCutting().or(callers::crossCutting);
        if (marker.isEmpty()) {
            return Optional.empty();
        }
        CrossCutting m = marker.get();
        if (m.symbol().equals(id)) {
            return Optional.of(new CrossCuttingReach(m, true, List.of()));
        }
        return Optional.of(new CrossCuttingReach(m, false, chain(m.symbol(), id, callers.sites())));
    }

    /**
     * The calls from {@code top} down to {@code target} through the callers search, where each caller appears once
     * with the callee it calls. Empty when the search does not hold the whole chain.
     */
    static List<CallSite> chain(SymbolId top, SymbolId target, List<CallSite> callers) {
        Map<SymbolId, CallSite> byCaller = new HashMap<>();
        for (CallSite site : callers) {
            byCaller.putIfAbsent(site.caller(), site);
        }
        List<CallSite> steps = new ArrayList<>();
        Set<SymbolId> seen = new HashSet<>();
        SymbolId at = top;
        while (!at.equals(target)) {
            CallSite next = byCaller.get(at);
            if (next == null || !seen.add(at) || steps.size() > DEPTH) {
                return List.of();
            }
            steps.add(next);
            at = next.callee();
        }
        return steps;
    }

    /**
     * Edges added and removed from or to the symbol, under either id it has. An edge from a lambda inside it counts as
     * from the symbol, as {@link CodeIntel#graphDiff} gives it.
     */
    private static EdgeChanges graphDiff(
            ChangedSymbol symbol, ChangeSet changes, IndexAvailability base, IndexAvailability head, CodeIntel intel) {
        if (base != IndexAvailability.READY || head != IndexAvailability.READY) {
            return new EdgeChanges(Answer.none(Coverage.INDEX_NOT_READY), Answer.none(Coverage.INDEX_NOT_READY));
        }
        Set<SymbolId> ids = new LinkedHashSet<>();
        symbol.headId().ifPresent(ids::add);
        symbol.baseId().ifPresent(ids::add);
        Set<Edge> added = new HashSet<>();
        Set<Edge> removed = new HashSet<>();
        Coverage coverage = Coverage.COMPLETE;
        for (SymbolId id : ids) {
            GraphDiff d = intel.graphDiff(changes.base(), changes.head(), Optional.of(id));
            if (!d.notReady().isEmpty()) {
                return new EdgeChanges(Answer.none(Coverage.INDEX_NOT_READY), Answer.none(Coverage.INDEX_NOT_READY));
            }
            if (d.truncated()) {
                coverage = Coverage.TRUNCATED;
            }
            d.added().stream()
                    .filter(e -> ids.contains(e.from()) || ids.contains(e.to()))
                    .forEach(added::add);
            d.removed().stream()
                    .filter(e -> ids.contains(e.from()) || ids.contains(e.to()))
                    .forEach(removed::add);
        }
        return new EdgeChanges(
                new Answer<>(added.stream().sorted(EDGE_ORDER).toList(), coverage),
                new Answer<>(removed.stream().sorted(EDGE_ORDER).toList(), coverage));
    }

    private record EdgeChanges(Answer<Edge> added, Answer<Edge> removed) {}

    private static SymbolImpact notSearched(ChangedSymbol symbol, ChangeSet changes) {
        Answer<CallSite> sites = Answer.none(Coverage.NOT_SEARCHED);
        Answer<EntryPath> paths = Answer.none(Coverage.NOT_SEARCHED);
        Answer<Edge> edges = Answer.none(Coverage.NOT_SEARCHED);
        return new SymbolImpact(
                symbol,
                symbol.headId().isPresent() ? changes.head() : changes.base(),
                sites,
                paths,
                sites,
                edges,
                edges,
                paths,
                List.of(),
                Optional.empty());
    }
}
