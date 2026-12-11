package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Whether a flow's edge holds in the index at one commit (overlay format P4): how one step reaches the next. Only a
 * reference the compiler resolved confirms an edge: a match by name does not. A symbol's references include those of
 * the lambdas and anonymous classes it contains, as a call made in a callback is still the method's.
 *
 * <ul>
 *   <li>{@code call}: a call, {@code super} call or constructor call to the next step.
 *   <li>{@code dispatch}: a call or method reference to a method the next step overrides, transitively.
 *   <li>{@code ref}: a method reference to the next step, or the lambda the step contains.
 *   <li>{@code via}: the step references the wrapper named by {@code via}, and the wrapper or the step reaches the next.
 *   <li>{@code skip}: calls folded on purpose: the next step is reachable within {@code skipDepth} calls, with
 *       dispatch.
 * </ul>
 *
 * <p>Every walk is bounded by {@code searchNodes} symbols.
 */
final class Edges {
    static final List<String> KINDS = List.of("call", "dispatch", "ref", "via", "skip");

    private static final Set<ReferenceKind> CALLS =
            EnumSet.of(ReferenceKind.CALL, ReferenceKind.SUPER_CALL, ReferenceKind.CONSTRUCTOR_CALL);
    private static final Set<ReferenceKind> REACHES = EnumSet.of(
            ReferenceKind.CALL,
            ReferenceKind.SUPER_CALL,
            ReferenceKind.CONSTRUCTOR_CALL,
            ReferenceKind.METHOD_REF,
            ReferenceKind.CONTAINS_LAMBDA);

    private final CodeFacts facts;
    private final CommitSha commit;
    private final int skipDepth;
    private final int maxNodes;
    private final Map<SymbolId, List<ReferenceFact>> from = new HashMap<>();
    private int visited;

    Edges(CodeFacts facts, CommitSha commit, int skipDepth, int maxNodes) {
        this.facts = facts;
        this.commit = commit;
        this.skipDepth = skipDepth;
        this.maxNodes = maxNodes;
    }

    /** Why the edge does not hold, or empty when it does. */
    Optional<String> check(SymbolId prev, SymbolId next, String edge, Optional<SymbolId> via) {
        return switch (edge) {
            case "call" -> holds(resolved(prev, next, CALLS), prev, next, CALLS, "no resolved call");
            case "dispatch" -> dispatch(prev, next);
            case "ref" ->
                holds(
                        resolved(prev, next, EnumSet.of(ReferenceKind.METHOD_REF))
                                || from(prev).stream()
                                        .anyMatch(r -> r.kind() == ReferenceKind.CONTAINS_LAMBDA
                                                && r.target().equals(next)),
                        prev,
                        next,
                        EnumSet.of(ReferenceKind.METHOD_REF),
                        "no method reference or lambda");
            case "via" -> via.map(v -> viaEdge(prev, next, v)).orElse(Optional.of("names no wrapper in via"));
            case "skip" ->
                reachable(prev, next) ? Optional.empty() : Optional.of("not reachable within " + skipDepth + " calls");
            default -> Optional.of("is not an edge kind");
        };
    }

    private Optional<String> holds(boolean ok, SymbolId prev, SymbolId next, Set<ReferenceKind> kinds, String missing) {
        if (ok) {
            return Optional.empty();
        }
        boolean byName = from(prev).stream()
                .anyMatch(
                        r -> kinds.contains(r.kind()) && r.target().equals(next) && r.confidence() == Confidence.NAME);
        return Optional.of(byName ? "the index matches it by name only, which doesn't confirm it" : missing);
    }

    private boolean resolved(SymbolId prev, SymbolId next, Set<ReferenceKind> kinds) {
        return from(prev).stream()
                .anyMatch(r ->
                        kinds.contains(r.kind()) && r.target().equals(next) && r.confidence() == Confidence.RESOLVED);
    }

    private Optional<String> dispatch(SymbolId prev, SymbolId next) {
        Set<SymbolId> supers = supers(next);
        boolean ok = from(prev).stream()
                .anyMatch(r -> (r.kind() == ReferenceKind.CALL || r.kind() == ReferenceKind.METHOD_REF)
                        && r.confidence() == Confidence.RESOLVED
                        && supers.contains(r.target()));
        return ok
                ? Optional.empty()
                : Optional.of(
                        "no resolved call to a method it overrides" + (supers.isEmpty() ? " (it overrides none)" : ""));
    }

    private Optional<String> viaEdge(SymbolId prev, SymbolId next, SymbolId wrapper) {
        Set<ReferenceKind> toWrapper = EnumSet.of(
                ReferenceKind.CALL, ReferenceKind.SUPER_CALL, ReferenceKind.CONSTRUCTOR_CALL, ReferenceKind.METHOD_REF);
        if (!resolved(prev, wrapper, toWrapper)) {
            return Optional.of("no resolved reference to the wrapper " + wrapper.simpleName());
        }
        if (resolved(prev, next, REACHES) || resolved(wrapper, next, REACHES)) {
            return Optional.empty();
        }
        return Optional.of("neither it nor the wrapper " + wrapper.simpleName() + " reaches the next step");
    }

    /** Methods the symbol overrides, transitively. */
    private Set<SymbolId> supers(SymbolId symbol) {
        Set<SymbolId> out = new HashSet<>();
        Deque<SymbolId> todo = new ArrayDeque<>(List.of(symbol));
        while (!todo.isEmpty() && out.size() < maxNodes) {
            for (SymbolId up : facts.overrides(commit, todo.pop())) {
                if (out.add(up)) {
                    todo.add(up);
                }
            }
        }
        return out;
    }

    /** Breadth first over resolved references and dispatch to overrides, at most {@code skipDepth} deep. */
    private boolean reachable(SymbolId start, SymbolId goal) {
        Set<SymbolId> seen = new HashSet<>(List.of(start));
        List<SymbolId> frontier = List.of(start);
        for (int depth = 0; depth < skipDepth && !frontier.isEmpty(); depth++) {
            List<SymbolId> nextFrontier = new ArrayList<>();
            for (SymbolId node : frontier) {
                for (ReferenceFact r : from(node)) {
                    if (!REACHES.contains(r.kind()) || r.confidence() == Confidence.NAME) {
                        continue;
                    }
                    List<SymbolId> targets = new ArrayList<>(List.of(r.target()));
                    if (r.kind() == ReferenceKind.CALL || r.kind() == ReferenceKind.METHOD_REF) {
                        targets.addAll(overriders(r.target()));
                    }
                    for (SymbolId t : targets) {
                        if (t.equals(goal)) {
                            return true;
                        }
                        if (seen.size() < maxNodes && seen.add(t)) {
                            nextFrontier.add(t);
                        }
                    }
                }
            }
            frontier = nextFrontier;
        }
        return false;
    }

    /** Methods overriding the symbol, transitively. */
    private Set<SymbolId> overriders(SymbolId symbol) {
        Set<SymbolId> out = new HashSet<>();
        Deque<SymbolId> todo = new ArrayDeque<>(List.of(symbol));
        while (!todo.isEmpty() && out.size() < maxNodes) {
            for (SymbolId down : facts.overriddenBy(commit, todo.pop())) {
                if (out.add(down)) {
                    todo.add(down);
                }
            }
        }
        return out;
    }

    /**
     * References made from the symbol, its lambdas and the methods of anonymous classes it creates, transitively, in
     * that order. Read once per symbol.
     */
    List<ReferenceFact> from(SymbolId symbol) {
        List<ReferenceFact> known = from.get(symbol);
        if (known != null) {
            return known;
        }
        List<ReferenceFact> out = new ArrayList<>();
        Set<SymbolId> seen = new HashSet<>(List.of(symbol));
        Deque<SymbolId> todo = new ArrayDeque<>(List.of(symbol));
        while (!todo.isEmpty() && visited < maxNodes) {
            visited++;
            for (ReferenceFact r : facts.referencesFrom(commit, todo.pop())) {
                out.add(r);
                if (r.kind() == ReferenceKind.CONTAINS_LAMBDA && seen.add(r.target())) {
                    todo.add(r.target());
                } else if (r.kind() == ReferenceKind.CONTAINS_CLASS) {
                    for (SymbolFact member : facts.symbolsIn(commit, r.path())) {
                        if (member.enclosing().equals(Optional.of(r.target())) && seen.add(member.id())) {
                            todo.add(member.id());
                        }
                    }
                }
            }
        }
        List<ReferenceFact> result = List.copyOf(out);
        from.put(symbol, result);
        return result;
    }
}
