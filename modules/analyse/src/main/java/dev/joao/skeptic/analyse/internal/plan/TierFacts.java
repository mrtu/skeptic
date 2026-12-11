package dev.joao.skeptic.analyse.internal.plan;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.changes.ChangedFile;
import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.analyse.impact.Coverage;
import dev.joao.skeptic.analyse.impact.CrossCuttingReach;
import dev.joao.skeptic.analyse.impact.ImpactReport;
import dev.joao.skeptic.analyse.impact.SymbolImpact;
import dev.joao.skeptic.analyse.plan.PlanReport;
import dev.joao.skeptic.analyse.plan.PlannedUnit;
import dev.joao.skeptic.analyse.plan.RiskBreakdown;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CompileErrorSource;
import dev.joao.skeptic.core.code.CompileErrorSource.CompileError;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tier 3 and tier 4 facts of DESIGN §6.7, measured from a built plan. Each fact is measured at the head from the
 * index, and an index side that could not answer gives a fact saying so, never an empty one.
 */
public final class TierFacts {
    /** The most compile errors read at each side. */
    static final int ERROR_LIMIT = 5_000;

    /** The most items a payload lists. */
    static final int PAYLOAD_ITEMS = 200;

    /** The most names a title lists. */
    static final int TITLE_NAMES = 3;

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();

    private TierFacts() {}

    /** {@code NEW_COMPILE_ERROR}: errors at the head that the merge-base does not have, by file and message. */
    public static List<Fact> newCompileErrors(
            PlanReport report, CodeFacts facts, Optional<CompileErrorSource> fallback) {
        ImpactReport impact = report.impact();
        if (impact.baseIndex() != IndexAvailability.READY || impact.headIndex() != IndexAvailability.READY) {
            return List.of(fact(
                    FactKind.NEW_COMPILE_ERROR,
                    impact.head(),
                    "compile errors not compared: " + indexes(impact),
                    unavailable(impact)));
        }
        return facts.snapshot(snapshot -> {
            Optional<CompileErrorSource> source = snapshot.compileErrors().or(() -> fallback);
            if (source.isEmpty()) {
                Map<String, Object> payload = new TreeMap<>();
                payload.put("available", false);
                payload.put("reason", "the index holds no compile errors");
                return List.of(fact(
                        FactKind.NEW_COMPILE_ERROR,
                        impact.head(),
                        "compile errors not available from this index",
                        payload));
            }
            List<CompileError> head = source.get().errors(impact.head(), Optional.empty(), ERROR_LIMIT + 1);
            List<CompileError> base = source.get().errors(impact.base(), Optional.empty(), ERROR_LIMIT + 1);
            boolean truncated = head.size() > ERROR_LIMIT || base.size() > ERROR_LIMIT;
            Map<RepoPath, RepoPath> basePaths = new HashMap<>();
            for (ChangedFile f : report.changes().files()) {
                f.basePath().ifPresent(b -> basePaths.put(f.path(), b));
            }
            Map<String, Integer> atBase = new HashMap<>();
            for (CompileError e : base.subList(0, Math.min(base.size(), ERROR_LIMIT))) {
                atBase.merge(e.path().value() + "\u0000" + e.message(), 1, Integer::sum);
            }
            List<CompileError> added = new ArrayList<>();
            for (CompileError e : head.subList(0, Math.min(head.size(), ERROR_LIMIT))) {
                String key = basePaths.getOrDefault(e.path(), e.path()).value() + "\u0000" + e.message();
                Integer n = atBase.get(key);
                if (n != null && n > 0) {
                    atBase.put(key, n - 1);
                } else {
                    added.add(e);
                }
            }
            Map<String, Object> payload = new TreeMap<>();
            payload.put("available", true);
            payload.put("count", added.size());
            payload.put("truncated", truncated);
            payload.put(
                    "errors",
                    added.stream()
                            .limit(50)
                            .map(e -> map("path", e.path().value(), "line", e.line(), "message", e.message()))
                            .toList());
            String title = added.isEmpty() && !truncated
                    ? "no compile errors at the head that the merge-base does not have"
                    : (truncated ? "at least " : "") + added.size() + " compile error" + plural(added.size())
                            + " at the head that the merge-base does not have, in "
                            + added.stream().map(CompileError::path).distinct().count() + " file"
                            + plural((int) added.stream()
                                    .map(CompileError::path)
                                    .distinct()
                                    .count());
            return List.of(fact(FactKind.NEW_COMPILE_ERROR, impact.head(), title, payload));
        });
    }

    /** {@code CHANGED_SYMBOL}: the changed symbols with their direct callers counts. */
    public static List<Fact> changedSymbols(PlanReport report) {
        ImpactReport impact = report.impact();
        if (!impact.symbolsAvailable()) {
            return List.of(fact(
                    FactKind.CHANGED_SYMBOL,
                    impact.head(),
                    "changed symbols unknown: " + indexes(impact),
                    unavailable(impact)));
        }
        List<SymbolImpact> all = impact.impacts();
        List<Map<String, Object>> symbols = new ArrayList<>();
        for (SymbolImpact s : all.stream().limit(PAYLOAD_ITEMS).toList()) {
            symbols.add(map(
                    "id", s.id().value(),
                    "kind", s.symbol().kind().name(),
                    "changeKinds", kinds(s.symbol().kinds()),
                    "layer", s.symbol().layer().name(),
                    "directCallers", s.directCallers(),
                    "callersCoverage", s.callers().coverage().name()));
        }
        Optional<SymbolImpact> most = all.stream()
                .filter(s -> s.directCallers() > 0)
                .max(Comparator.comparingInt(SymbolImpact::directCallers)
                        .thenComparing(SymbolImpact::id, Comparator.reverseOrder()));
        String title = all.size() + " changed symbol" + plural(all.size())
                + most.map(s -> ", most called " + s.id().simpleName() + " ("
                                + atLeast(s.callers().coverage()) + s.directCallers() + " direct caller"
                                + plural(s.directCallers()) + ")")
                        .orElse(all.isEmpty() ? "" : ", none with known callers");
        Map<String, Object> payload = new TreeMap<>();
        payload.put("available", true);
        payload.put("complete", report.changes().symbolsComplete());
        payload.put("count", all.size());
        payload.put("listed", symbols.size());
        payload.put("symbols", symbols);
        return List.of(fact(FactKind.CHANGED_SYMBOL, impact.head(), title, payload));
    }

    /** {@code TEST_REACH}: which changed methods tests reach, and {@code UNTESTED_SYMBOL}: those none reaches. */
    public static List<Fact> testReach(PlanReport report) {
        ImpactReport impact = report.impact();
        if (!impact.symbolsAvailable()) {
            String why = "test reach unknown: " + indexes(impact);
            return List.of(
                    fact(FactKind.TEST_REACH, impact.head(), why, unavailable(impact)),
                    fact(FactKind.UNTESTED_SYMBOL, impact.head(), why, unavailable(impact)));
        }
        List<SymbolImpact> code = impact.impacts().stream()
                .filter(s -> s.symbol().headId().isPresent())
                .filter(s -> !s.symbol().layer().testOnly())
                .filter(s ->
                        s.symbol().kind() == SymbolKind.METHOD || s.symbol().kind() == SymbolKind.CONSTRUCTOR)
                .toList();
        List<SymbolImpact> tested = code.stream().filter(SymbolImpact::tested).toList();
        List<SymbolImpact> untested =
                code.stream().filter(SymbolImpact::knownUntested).toList();
        List<SymbolImpact> unknown =
                code.stream().filter(s -> !s.tested() && !s.knownUntested()).toList();

        List<Map<String, Object>> reach = new ArrayList<>();
        for (SymbolImpact s : code.stream().limit(PAYLOAD_ITEMS).toList()) {
            Set<String> names = new LinkedHashSet<>();
            s.tests().items().forEach(p -> names.add(p.entryPoint().displayName()));
            reach.add(map(
                    "id", s.id().value(),
                    "tests", names.stream().limit(5).toList(),
                    "testCount", names.size(),
                    "coverage", s.tests().coverage().name()));
        }
        Map<String, Object> reachPayload = new TreeMap<>();
        reachPayload.put("methods", code.size());
        reachPayload.put("tested", tested.size());
        reachPayload.put("unknown", unknown.size());
        reachPayload.put("symbols", reach);
        String reachTitle = tested.size() + " of " + code.size() + " changed method" + plural(code.size())
                + " reached by tests" + (unknown.isEmpty() ? "" : ", " + unknown.size() + " not known");

        Map<String, Object> untestedPayload = new TreeMap<>();
        untestedPayload.put(
                "symbols",
                untested.stream().limit(PAYLOAD_ITEMS).map(s -> s.id().value()).toList());
        untestedPayload.put(
                "unknown",
                unknown.stream().limit(PAYLOAD_ITEMS).map(s -> s.id().value()).toList());
        String untestedTitle = untested.isEmpty()
                ? (unknown.isEmpty()
                        ? "no changed method is known to be untested"
                        : "untested methods not known: " + unknown.size() + " changed method" + plural(unknown.size())
                                + " not searched completely")
                : untested.size() + " changed method" + plural(untested.size()) + " no test reaches: "
                        + names(untested.stream().map(SymbolImpact::id).toList());
        return List.of(
                fact(FactKind.TEST_REACH, impact.head(), reachTitle, reachPayload),
                fact(FactKind.UNTESTED_SYMBOL, impact.head(), untestedTitle, untestedPayload));
    }

    /** {@code CHANGE_KIND}: how the symbols changed, counted by kind. */
    public static List<Fact> changeKinds(PlanReport report) {
        ImpactReport impact = report.impact();
        if (!impact.symbolsAvailable()) {
            return List.of(fact(
                    FactKind.CHANGE_KIND,
                    impact.head(),
                    "change kinds unknown: " + indexes(impact),
                    unavailable(impact)));
        }
        Map<ChangeKind, Integer> counts = new EnumMap<>(ChangeKind.class);
        List<Map<String, Object>> symbols = new ArrayList<>();
        for (SymbolImpact s : impact.impacts()) {
            s.symbol().kinds().forEach(k -> counts.merge(k, 1, Integer::sum));
            if (symbols.size() < PAYLOAD_ITEMS) {
                symbols.add(map(
                        "id", s.id().value(), "changeKinds", kinds(s.symbol().kinds())));
            }
        }
        Map<String, Integer> byName = new TreeMap<>();
        counts.forEach((k, v) -> byName.put(k.name().toLowerCase(Locale.ROOT), v));
        List<String> parts = new ArrayList<>();
        counts.entrySet().stream()
                .sorted(Map.Entry.<ChangeKind, Integer>comparingByValue()
                        .reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> parts.add(e.getValue() + " " + e.getKey().name().toLowerCase(Locale.ROOT)));
        Map<String, Object> payload = new TreeMap<>();
        payload.put("counts", byName);
        payload.put("symbols", symbols);
        String title = parts.isEmpty() ? "no symbol changed" : "change kinds: " + String.join(", ", parts);
        return List.of(fact(FactKind.CHANGE_KIND, impact.head(), title, payload));
    }

    /** {@code ENTRY_POINT_REACHED}: the entry points changed code reaches, and the cross-cutting markers. */
    public static List<Fact> entryPoints(PlanReport report) {
        ImpactReport impact = report.impact();
        if (!impact.symbolsAvailable()) {
            return List.of(fact(
                    FactKind.ENTRY_POINT_REACHED,
                    impact.head(),
                    "entry points reached unknown: " + indexes(impact),
                    unavailable(impact)));
        }
        Map<String, EntryPointFact> entries = new TreeMap<>();
        Map<String, Set<String>> from = new HashMap<>();
        Map<SymbolId, CrossCuttingReach> cross = new TreeMap<>();
        Map<SymbolId, Set<String>> crossFrom = new HashMap<>();
        Coverage coverage = Coverage.COMPLETE;
        for (SymbolImpact s : impact.impacts()) {
            coverage = coverage.worst(s.entryPoints().coverage());
            for (EntryPath p : s.entryPoints().items()) {
                String key = Risk.key(p.entryPoint());
                entries.putIfAbsent(key, p.entryPoint());
                from.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(s.id().value());
            }
            s.crossCutting().ifPresent(c -> {
                cross.putIfAbsent(c.marker().symbol(), new CrossCuttingReach(c.marker(), true, List.of()));
                crossFrom
                        .computeIfAbsent(c.marker().symbol(), k -> new LinkedHashSet<>())
                        .add(s.id().value());
            });
        }
        List<Map<String, Object>> listed = new ArrayList<>();
        entries.entrySet().stream()
                .limit(PAYLOAD_ITEMS)
                .forEach(e -> listed.add(map(
                        "symbol", e.getValue().symbol().value(),
                        "kind", e.getValue().kind().name(),
                        "displayName", e.getValue().displayName(),
                        "from", List.copyOf(from.getOrDefault(e.getKey(), Set.of())))));
        List<Map<String, Object>> markers = new ArrayList<>();
        for (Map.Entry<SymbolId, CrossCuttingReach> e : cross.entrySet()) {
            markers.add(map(
                    "symbol", e.getKey().value(),
                    "kind", e.getValue().marker().kind().name(),
                    "wraps", e.getValue().marker().wraps(),
                    "summary", e.getValue().summary(),
                    "from", List.copyOf(crossFrom.getOrDefault(e.getKey(), Set.of()))));
        }
        Map<String, Object> payload = new TreeMap<>();
        payload.put("coverage", coverage.name());
        payload.put("count", entries.size());
        payload.put("entryPoints", listed);
        payload.put("crossCutting", markers);
        List<String> names = entries.values().stream()
                .map(EntryPointFact::displayName)
                .limit(TITLE_NAMES)
                .toList();
        StringBuilder title = new StringBuilder()
                .append(atLeast(coverage))
                .append(entries.size())
                .append(" entry point")
                .append(plural(entries.size()))
                .append(" reached");
        if (!names.isEmpty()) {
            title.append(": ").append(String.join(", ", names));
            if (entries.size() > names.size()) {
                title.append(" and ").append(entries.size() - names.size()).append(" more");
            }
        }
        for (Map.Entry<SymbolId, CrossCuttingReach> e : cross.entrySet()) {
            title.append("; ")
                    .append(e.getKey().simpleName())
                    .append(" ")
                    .append(e.getValue().summary());
        }
        return List.of(fact(FactKind.ENTRY_POINT_REACHED, impact.head(), title.toString(), payload));
    }

    /** {@code GRAPH_DIFF}: the call edges the PR adds and removes from or to its changed symbols. */
    public static List<Fact> graphDiff(PlanReport report) {
        ImpactReport impact = report.impact();
        if (!impact.symbolsAvailable()) {
            return List.of(fact(
                    FactKind.GRAPH_DIFF,
                    impact.head(),
                    "call-graph diff unknown: " + indexes(impact),
                    unavailable(impact)));
        }
        Set<Edge> added = new LinkedHashSet<>();
        Set<Edge> removed = new LinkedHashSet<>();
        Coverage coverage = Coverage.COMPLETE;
        for (SymbolImpact s : impact.impacts()) {
            added.addAll(s.added().items());
            removed.addAll(s.removed().items());
            coverage = coverage.worst(s.added().coverage());
        }
        Comparator<Edge> order =
                Comparator.comparing(Edge::from).thenComparing(Edge::to).thenComparing(Edge::kind);
        Map<String, Object> payload = new TreeMap<>();
        payload.put("coverage", coverage.name());
        payload.put("added", edges(added, order));
        payload.put("removed", edges(removed, order));
        payload.put("addedCount", added.size());
        payload.put("removedCount", removed.size());
        String title = coverage == Coverage.INDEX_NOT_READY
                ? "call-graph diff unknown: an index side is not ready"
                : atLeast(coverage) + added.size() + " call edge" + plural(added.size()) + " added and "
                        + removed.size() + " removed around the changed symbols";
        return List.of(fact(FactKind.GRAPH_DIFF, impact.head(), title, payload));
    }

    /** {@code RISK}: the units in risk order with each term of the formula. */
    public static List<Fact> risk(PlanReport report) {
        List<Map<String, Object>> units = new ArrayList<>();
        for (PlannedUnit u : report.units().stream().limit(PAYLOAD_ITEMS).toList()) {
            RiskBreakdown r = u.risk();
            units.add(map(
                    "id", u.unit().id(),
                    "title", u.unit().title(),
                    "layer", u.layer().name(),
                    "risk", r.total(),
                    "terms",
                            map(
                                    "layer", r.layer(),
                                    "callers", round(r.callers()),
                                    "entryPoints", r.entryPoints(),
                                    "signals", r.signals(),
                                    "noTest", r.noTest(),
                                    "testOrDocsOnly", r.testOrDocsOnly())));
        }
        Map<String, Object> payload = new TreeMap<>();
        payload.put("count", report.units().size());
        payload.put("units", units);
        List<String> top = report.units().stream()
                .limit(TITLE_NAMES)
                .map(u ->
                        u.unit().id() + " " + u.unit().title() + " (" + u.unit().risk() + ")")
                .toList();
        String title = top.isEmpty() ? "no review units" : "risk order: " + String.join(", ", top);
        return List.of(fact(FactKind.RISK, report.impact().head(), title, payload));
    }

    private static List<Map<String, Object>> edges(Set<Edge> edges, Comparator<Edge> order) {
        return edges.stream()
                .sorted(order)
                .limit(PAYLOAD_ITEMS)
                .map(e -> map(
                        "from",
                        e.from().value(),
                        "to",
                        e.to().value(),
                        "kind",
                        e.kind().name()))
                .toList();
    }

    private static Fact fact(FactKind kind, CommitSha commit, String title, Map<String, Object> payload) {
        return new Fact("F0", kind, FactSource.INDEX, commit, title, MAPPER.writeValueAsString(payload));
    }

    private static Map<String, Object> unavailable(ImpactReport impact) {
        Map<String, Object> payload = new TreeMap<>();
        payload.put("available", false);
        payload.put("baseIndex", impact.baseIndex().name());
        payload.put("headIndex", impact.headIndex().name());
        return payload;
    }

    private static String indexes(ImpactReport impact) {
        return "the merge-base index is "
                + impact.baseIndex().name().toLowerCase(Locale.ROOT).replace('_', ' ') + " and the head index is "
                + impact.headIndex().name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static List<String> kinds(Set<ChangeKind> kinds) {
        return kinds.stream().map(k -> k.name().toLowerCase(Locale.ROOT)).toList();
    }

    private static String names(List<SymbolId> ids) {
        List<String> names =
                ids.stream().limit(TITLE_NAMES).map(SymbolId::simpleName).toList();
        return String.join(", ", names)
                + (ids.size() > names.size() ? " and " + (ids.size() - names.size()) + " more" : "");
    }

    private static String atLeast(Coverage c) {
        return c.complete() ? "" : "at least ";
    }

    private static String plural(int n) {
        return n == 1 ? "" : "s";
    }

    private static double round(double v) {
        return Math.round(v * 10_000.0) / 10_000.0;
    }

    /** A map of alternating keys and values, in key order. */
    private static Map<String, Object> map(Object... keysAndValues) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            m.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return new TreeMap<>(m);
    }
}
