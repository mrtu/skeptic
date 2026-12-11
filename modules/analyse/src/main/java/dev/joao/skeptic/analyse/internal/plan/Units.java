package dev.joao.skeptic.analyse.internal.plan;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.changes.ChangedFile;
import dev.joao.skeptic.analyse.changes.ChangedSymbol;
import dev.joao.skeptic.analyse.changes.Layer;
import dev.joao.skeptic.analyse.impact.ImpactReport;
import dev.joao.skeptic.analyse.impact.SymbolImpact;
import dev.joao.skeptic.analyse.plan.PlannedUnit;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Signal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/** Groups a PR's changes into review units (DESIGN §6.6) and gives each the signals about it. */
public final class Units {
    private static final Set<ReferenceKind> CALLS = Set.of(
            ReferenceKind.CALL, ReferenceKind.SUPER_CALL, ReferenceKind.CONSTRUCTOR_CALL, ReferenceKind.METHOD_REF);

    private Units() {}

    /**
     * A unit before it is ordered.
     *
     * @param symbols the main symbol first, then the others in change set order
     * @param files for a files unit, its files by path
     * @param signals the signals about the unit, in report order
     */
    public record Draft(
            PlannedUnit.Kind kind,
            Layer layer,
            String title,
            List<SymbolImpact> symbols,
            List<ChangedFile> files,
            List<Signal> signals) {
        public Draft {
            symbols = List.copyOf(symbols);
            files = List.copyOf(files);
            signals = List.copyOf(signals);
        }

        Draft withSignals(List<Signal> s) {
            return new Draft(kind, layer, title, symbols, files, s);
        }

        /** The ids the unit's symbols have at either side. */
        public Set<SymbolId> ids() {
            Set<SymbolId> ids = new LinkedHashSet<>();
            for (SymbolImpact s : symbols) {
                s.symbol().headId().ifPresent(ids::add);
                s.symbol().baseId().ifPresent(ids::add);
            }
            return ids;
        }

        /** The unit's files: its symbols' files at either side, or its own files, in order, without repeats. */
        public List<RepoPath> paths() {
            Set<RepoPath> paths = new LinkedHashSet<>();
            for (SymbolImpact s : symbols) {
                paths.add(s.symbol().location().path());
                s.symbol().basePath().ifPresent(paths::add);
            }
            files.forEach(f -> paths.add(f.path()));
            return List.copyOf(paths);
        }
    }

    /** The units of a PR, in change set order, and the signals no unit holds (PR-wide). */
    public record Grouping(List<Draft> units, List<Signal> prWide) {
        public Grouping {
            units = List.copyOf(units);
            prWide = List.copyOf(prWide);
        }
    }

    /** Groups the changes and gives out the signals. */
    public static Grouping group(ChangeSet changes, ImpactReport impact, List<Signal> signals) {
        List<Draft> drafts = new ArrayList<>();
        List<SymbolImpact> all = impact.impacts();
        boolean[] used = new boolean[all.size()];
        wholeTypes(all, used, drafts);
        members(all, used, drafts);
        files(changes, all, drafts);
        return assign(drafts, signals);
    }

    /** A type added or removed whole, with its members, nested types included. */
    private static void wholeTypes(List<SymbolImpact> all, boolean[] used, List<Draft> drafts) {
        for (int i = 0; i < all.size(); i++) {
            SymbolImpact type = all.get(i);
            ChangedSymbol t = type.symbol();
            if (used[i] || !t.kind().isType()) {
                continue;
            }
            Optional<ChangeKind> whole = t.kinds().contains(ChangeKind.ADDED)
                    ? Optional.of(ChangeKind.ADDED)
                    : t.kinds().contains(ChangeKind.REMOVED) ? Optional.of(ChangeKind.REMOVED) : Optional.empty();
            if (whole.isEmpty()) {
                continue;
            }
            List<SymbolImpact> members = new ArrayList<>();
            members.add(type);
            used[i] = true;
            for (int j = 0; j < all.size(); j++) {
                SymbolImpact m = all.get(j);
                if (!used[j] && m.symbol().kinds().equals(Set.of(whole.get())) && inside(m.id(), type.id())) {
                    members.add(m);
                    used[j] = true;
                }
            }
            boolean added = whole.get() == ChangeKind.ADDED;
            drafts.add(new Draft(
                    added ? PlannedUnit.Kind.ADDED_TYPE : PlannedUnit.Kind.REMOVED_TYPE,
                    t.layer(),
                    type.id().simpleName() + (added ? " (added type)" : " (removed type)"),
                    members,
                    List.of(),
                    List.of()));
        }
    }

    /** True when {@code member} is declared in {@code type} or in a type nested in it. */
    private static boolean inside(SymbolId member, SymbolId type) {
        String t = member.typeName();
        return !member.equals(type) && (t.equals(type.value()) || t.startsWith(type.value() + "$"));
    }

    /**
     * One unit per changed member, a member joining another's unit when that changed member of its type is its only
     * direct caller, or the only method it calls.
     */
    private static void members(List<SymbolImpact> all, boolean[] used, List<Draft> drafts) {
        Map<SymbolId, Integer> byId = new HashMap<>();
        for (int i = 0; i < all.size(); i++) {
            if (!used[i]) {
                int at = i;
                all.get(i).symbol().headId().ifPresent(id -> byId.putIfAbsent(id, at));
                all.get(i).symbol().baseId().ifPresent(id -> byId.putIfAbsent(id, at));
            }
        }
        int[] joins = new int[all.size()];
        for (int i = 0; i < all.size(); i++) {
            joins[i] = used[i] ? -1 : partner(i, all, byId);
        }
        Map<Integer, List<SymbolImpact>> groups = new LinkedHashMap<>();
        for (int i = 0; i < all.size(); i++) {
            if (!used[i]) {
                groups.computeIfAbsent(root(i, joins, all), k -> new ArrayList<>())
                        .add(all.get(i));
            }
        }
        for (Map.Entry<Integer, List<SymbolImpact>> g : groups.entrySet()) {
            SymbolImpact main = all.get(g.getKey());
            List<SymbolImpact> members = new ArrayList<>();
            members.add(main);
            g.getValue().stream().filter(m -> !m.id().equals(main.id())).forEach(members::add);
            String title =
                    main.id().simpleName() + (members.size() > 1 ? " and " + (members.size() - 1) + " more" : "");
            drafts.add(new Draft(PlannedUnit.Kind.MEMBER, main.symbol().layer(), title, members, List.of(), List.of()));
        }
    }

    /** The index of the changed member of the same type that member {@code i} joins, or -1. */
    private static int partner(int i, List<SymbolImpact> all, Map<SymbolId, Integer> byId) {
        SymbolImpact a = all.get(i);
        if (!callable(a)) {
            return -1;
        }
        if (a.callers().coverage().complete()) {
            Set<SymbolId> callers = new LinkedHashSet<>();
            for (CallSite c : a.callers().items()) {
                if (c.depth() == 1) {
                    callers.add(c.caller());
                }
            }
            int only = only(i, callers, all, byId);
            if (only >= 0) {
                return only;
            }
        }
        if (a.callees().coverage().complete()) {
            Set<SymbolId> callees = new LinkedHashSet<>();
            for (CallSite c : a.callees().items()) {
                if (CALLS.contains(c.kind())) {
                    callees.add(c.callee());
                }
            }
            return only(i, callees, all, byId);
        }
        return -1;
    }

    private static int only(int i, Set<SymbolId> ids, List<SymbolImpact> all, Map<SymbolId, Integer> byId) {
        if (ids.size() != 1) {
            return -1;
        }
        Integer b = byId.get(ids.iterator().next());
        if (b == null || b == i) {
            return -1;
        }
        SymbolImpact other = all.get(b);
        if (!callable(other) || !other.id().typeName().equals(all.get(i).id().typeName())) {
            return -1;
        }
        return b;
    }

    private static boolean callable(SymbolImpact s) {
        SymbolKind k = s.symbol().kind();
        return k == SymbolKind.METHOD || k == SymbolKind.CONSTRUCTOR;
    }

    /** The member a chain of joins ends at, or the smallest id of a cycle of joins. */
    private static int root(int i, int[] joins, List<SymbolImpact> all) {
        List<Integer> path = new ArrayList<>();
        Set<Integer> seen = new HashSet<>();
        int at = i;
        while (seen.add(at)) {
            path.add(at);
            if (joins[at] < 0) {
                return at;
            }
            at = joins[at];
        }
        List<Integer> cycle = path.subList(path.indexOf(at), path.size());
        return cycle.stream().min(Comparator.comparing(k -> all.get(k).id())).orElseThrow();
    }

    /** One unit per layer for the changed files that hold no changed symbol. */
    private static void files(ChangeSet changes, List<SymbolImpact> all, List<Draft> drafts) {
        Set<RepoPath> covered = new HashSet<>();
        for (SymbolImpact s : all) {
            s.symbol().headPath().ifPresent(covered::add);
            s.symbol().basePath().ifPresent(covered::add);
        }
        Map<String, List<ChangedFile>> byLayer = new LinkedHashMap<>();
        for (ChangedFile f : changes.files()) {
            if (covered.contains(f.path())) {
                continue;
            }
            byLayer.computeIfAbsent(f.layer().name(), k -> new ArrayList<>()).add(f);
        }
        for (Map.Entry<String, List<ChangedFile>> e : byLayer.entrySet()) {
            List<ChangedFile> files = e.getValue();
            String title =
                    files.size() == 1 ? files.getFirst().path().value() : e.getKey() + ": " + files.size() + " files";
            drafts.add(new Draft(PlannedUnit.Kind.FILES, files.getFirst().layer(), title, List.of(), files, List.of()));
        }
    }

    /**
     * Gives each signal to one unit: the unit holding its symbol, else the one whose symbol's declaration holds its
     * line (the innermost), else the first holding its file. A signal no unit holds is PR-wide.
     */
    private static Grouping assign(List<Draft> drafts, List<Signal> signals) {
        List<List<Signal>> given = new ArrayList<>();
        drafts.forEach(d -> given.add(new ArrayList<>()));
        List<Signal> prWide = new ArrayList<>();
        for (Signal s : signals) {
            OptionalInt unit = bySymbol(drafts, s);
            if (unit.isEmpty()) {
                unit = byLine(drafts, s);
            }
            if (unit.isEmpty()) {
                unit = byPath(drafts, s);
            }
            if (unit.isPresent()) {
                given.get(unit.getAsInt()).add(s);
            } else {
                prWide.add(s);
            }
        }
        List<Draft> out = new ArrayList<>();
        for (int i = 0; i < drafts.size(); i++) {
            out.add(drafts.get(i).withSignals(given.get(i)));
        }
        return new Grouping(out, prWide);
    }

    private static OptionalInt bySymbol(List<Draft> drafts, Signal s) {
        if (s.symbol().isEmpty()) {
            return OptionalInt.empty();
        }
        for (int i = 0; i < drafts.size(); i++) {
            if (drafts.get(i).ids().contains(s.symbol().get())) {
                return OptionalInt.of(i);
            }
        }
        return OptionalInt.empty();
    }

    private static OptionalInt byLine(List<Draft> drafts, Signal s) {
        if (s.path().isEmpty() || s.line().isEmpty()) {
            return OptionalInt.empty();
        }
        RepoPath path = s.path().get();
        int line = s.line().getAsInt();
        OptionalInt best = OptionalInt.empty();
        int bestLength = Integer.MAX_VALUE;
        for (int i = 0; i < drafts.size(); i++) {
            for (SymbolImpact m : drafts.get(i).symbols()) {
                Optional<SourceLocation> head = m.symbol().headLocation();
                if (head.isPresent()
                        && head.get().path().equals(path)
                        && head.get().lines().contains(line)
                        && head.get().lines().length() < bestLength) {
                    best = OptionalInt.of(i);
                    bestLength = head.get().lines().length();
                }
            }
        }
        return best;
    }

    private static OptionalInt byPath(List<Draft> drafts, Signal s) {
        if (s.path().isEmpty()) {
            return OptionalInt.empty();
        }
        for (int i = 0; i < drafts.size(); i++) {
            if (drafts.get(i).paths().contains(s.path().get())) {
                return OptionalInt.of(i);
            }
        }
        return OptionalInt.empty();
    }
}
