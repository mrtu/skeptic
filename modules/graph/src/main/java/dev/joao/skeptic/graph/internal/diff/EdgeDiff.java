package dev.joao.skeptic.graph.internal.diff;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.graph.internal.query.CallGraph;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Call graph edges added and removed between two commits. Edges are the {@link CallGraph#EDGE_KINDS} references
 * without position, so moving a call within a method is not a change. When either commit is not fully indexed
 * the diff is empty rather than reporting every edge of the other commit.
 */
public final class EdgeDiff {
    private EdgeDiff() {}

    public static GraphDiff between(CodeFacts facts, CommitSha base, CommitSha head, Optional<SymbolId> symbol) {
        if (!ready(facts, base) || !ready(facts, head)) {
            return new GraphDiff(Set.of(), Set.of());
        }
        Set<Edge> before = edges(facts, base, symbol);
        Set<Edge> after = edges(facts, head, symbol);
        Set<Edge> added = new HashSet<>(after);
        added.removeAll(before);
        Set<Edge> removed = new HashSet<>(before);
        removed.removeAll(after);
        return new GraphDiff(added, removed);
    }

    private static boolean ready(CodeFacts facts, CommitSha commit) {
        return facts.status(commit)
                .filter(s -> s.state() == IndexStatus.State.READY)
                .isPresent();
    }

    private static Set<Edge> edges(CodeFacts facts, CommitSha commit, Optional<SymbolId> symbol) {
        try (Stream<ReferenceFact> references = facts.references(commit)) {
            return references
                    .filter(r -> CallGraph.EDGE_KINDS.contains(r.kind()))
                    .filter(r -> symbol.map(
                                    s -> r.from().equals(s) || r.target().equals(s))
                            .orElse(true))
                    .map(r -> new Edge(r.from(), r.target(), r.kind()))
                    .collect(Collectors.toSet());
        }
    }
}
