package dev.joao.skeptic.graph.internal.query;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * The call graph of one commit, read edge by edge from {@link CodeFacts} (DESIGN §9.4).
 *
 * <ul>
 *   <li>A <b>call edge</b> is a {@code CALL}, {@code SUPER_CALL}, {@code CONSTRUCTOR_CALL} or {@code METHOD_REF}
 *       reference.
 *   <li>A <b>dispatch edge</b> is a call to a method that the callee overrides, directly or transitively, with
 *       confidence {@code DISPATCH} and {@code via} set to the method actually called. Methods outside the index
 *       (JDK and libraries) are not expanded, and neither is a {@code SUPER_CALL}, which is bound statically.
 *   <li>A <b>containment edge</b> joins a lambda to the method that contains it ({@code CONTAINS_LAMBDA}), and a
 *       method of an anonymous class to the method that creates the class ({@code CONTAINS_CLASS}). A lambda runs
 *       on behalf of its enclosing method, so containment does not add a level of depth.
 * </ul>
 */
public final class CallGraph {
    /** Reference kinds that are call edges. */
    public static final Set<ReferenceKind> CALL_KINDS = EnumSet.of(
            ReferenceKind.CALL, ReferenceKind.SUPER_CALL, ReferenceKind.CONSTRUCTOR_CALL, ReferenceKind.METHOD_REF);

    /** Reference kinds that form the call graph: calls plus containment of lambdas and anonymous classes. */
    public static final Set<ReferenceKind> EDGE_KINDS = EnumSet.of(
            ReferenceKind.CALL,
            ReferenceKind.SUPER_CALL,
            ReferenceKind.CONSTRUCTOR_CALL,
            ReferenceKind.METHOD_REF,
            ReferenceKind.CONTAINS_LAMBDA,
            ReferenceKind.CONTAINS_CLASS);

    private final CodeFacts facts;
    private final CommitSha commit;

    public CallGraph(CodeFacts facts, CommitSha commit) {
        this.facts = facts;
        this.commit = commit;
    }

    public CommitSha commit() {
        return commit;
    }

    public CodeFacts facts() {
        return facts;
    }

    public Optional<SymbolFact> symbol(SymbolId id) {
        return facts.symbol(commit, id);
    }

    /**
     * Call and dispatch edges into {@code callee}, each as a call site at {@code depth}. Direct calls come
     * first, in path and line order, then dispatch edges ordered by the overridden method.
     */
    public List<CallSite> callsInto(SymbolId callee, int depth) {
        List<CallSite> sites = new ArrayList<>();
        for (ReferenceFact ref : facts.referencesTo(commit, callee)) {
            if (CALL_KINDS.contains(ref.kind())) {
                sites.add(site(ref, callee, ref.confidence(), Optional.empty(), depth));
            }
        }
        for (SymbolId overridden : ancestors(callee)) {
            for (ReferenceFact ref : facts.referencesTo(commit, overridden)) {
                if (CALL_KINDS.contains(ref.kind()) && ref.kind() != ReferenceKind.SUPER_CALL) {
                    Confidence confidence = weaker(ref.confidence(), Confidence.DISPATCH);
                    sites.add(site(ref, callee, confidence, Optional.of(overridden), depth));
                }
            }
        }
        return sites;
    }

    /**
     * Containment edges into {@code node}: the methods containing it when it is a lambda, or creating its class
     * when it is a method of an anonymous class. The call site's callee is {@code node}.
     */
    public List<CallSite> containersOf(SymbolId node, int depth) {
        List<CallSite> sites = new ArrayList<>();
        for (ReferenceFact ref : facts.referencesTo(commit, node)) {
            if (ref.kind() == ReferenceKind.CONTAINS_LAMBDA) {
                sites.add(site(ref, node, ref.confidence(), Optional.empty(), depth));
            }
        }
        Optional<SymbolId> anonymousClass = symbol(node)
                .flatMap(SymbolFact::enclosing)
                .flatMap(this::symbol)
                .filter(s -> s.kind() == SymbolKind.ANONYMOUS_CLASS)
                .map(SymbolFact::id);
        if (anonymousClass.isPresent()) {
            for (ReferenceFact ref : facts.referencesTo(commit, anonymousClass.get())) {
                if (ref.kind() == ReferenceKind.CONTAINS_CLASS) {
                    sites.add(site(ref, node, ref.confidence(), Optional.empty(), depth));
                }
            }
        }
        return sites;
    }

    /** The symbols a type declares directly (methods, fields, nested types), in source order. */
    public List<SymbolFact> members(SymbolId type) {
        Optional<SymbolFact> declared = symbol(type);
        if (declared.isEmpty()) {
            return List.of();
        }
        return facts.symbolsIn(commit, declared.get().location().path()).stream()
                .filter(s -> s.enclosing().filter(type::equals).isPresent())
                .toList();
    }

    /**
     * Indexed methods that {@code method} overrides, transitively, nearest first. Methods outside the index stop
     * the walk, because what they override is not known.
     */
    public List<SymbolId> ancestors(SymbolId method) {
        return walk(method, m -> facts.overrides(commit, m));
    }

    /** Indexed methods that override {@code method}, transitively, nearest first. */
    public List<SymbolId> descendants(SymbolId method) {
        return walk(method, m -> facts.overriddenBy(commit, m));
    }

    private List<SymbolId> walk(SymbolId start, Function<SymbolId, Set<SymbolId>> next) {
        Set<SymbolId> seen = new LinkedHashSet<>();
        Deque<SymbolId> queue = new ArrayDeque<>(List.of(start));
        while (!queue.isEmpty()) {
            SymbolId current = queue.removeFirst();
            for (SymbolId found : next.apply(current).stream().sorted().toList()) {
                if (!found.equals(start) && symbol(found).isPresent() && seen.add(found)) {
                    queue.addLast(found);
                }
            }
        }
        return List.copyOf(seen);
    }

    private static CallSite site(
            ReferenceFact ref, SymbolId callee, Confidence confidence, Optional<SymbolId> via, int depth) {
        return new CallSite(ref.from(), callee, ref.path(), ref.line(), ref.kind(), confidence, via, depth);
    }

    /** The less certain of two confidences: {@code RESOLVED} before {@code DISPATCH} before {@code NAME}. */
    static Confidence weaker(Confidence a, Confidence b) {
        return a.compareTo(b) >= 0 ? a : b;
    }
}
