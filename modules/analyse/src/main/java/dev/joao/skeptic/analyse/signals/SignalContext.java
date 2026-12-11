package dev.joao.skeptic.analyse.signals;

import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.internal.signals.Quote;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Signal;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * What a detector reads.
 *
 * @param scope the review: PR, base and head
 * @param diff the PR's three-dot diff, from {@code base.commit()} to {@code head.commit()}
 * @param changes ANA-1's change set for the diff
 * @param git the commits' files
 * @param base the merge-base and its index
 * @param head the head and its index
 * @param rules the name rules (DAO types, HTTP clients, timeout setters, tenant parameters and the rest)
 * @param weights the weight of each kind, applied by {@link #signal}
 */
public record SignalContext(
        ReviewScope scope,
        PrDiff diff,
        ChangeSet changes,
        GitObjects git,
        IndexSide base,
        IndexSide head,
        SignalRules rules,
        SignalWeights weights) {
    /** Longest message a signal carries, in characters. Longer ones are cut. */
    public static final int MAX_MESSAGE = 500;

    public SignalContext {
        if (!diff.mergeBase().equals(base.commit()) || !diff.head().equals(head.commit())) {
            throw new IllegalArgumentException("the sides are not the diff's merge-base and head");
        }
    }

    /**
     * A signal of a kind with its weight. Untrusted text (file names, code, schema names) must already be quoted in
     * {@code message}.
     *
     * @param line a line at the head, absent for something that exists only at the merge-base
     */
    public Signal signal(
            String kind, Optional<SymbolId> symbol, Optional<RepoPath> path, OptionalInt line, String message) {
        return new Signal(kind, symbol, path, line, Quote.cut(message, MAX_MESSAGE), weights.weight(kind));
    }
}
