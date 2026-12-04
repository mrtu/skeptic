package dev.joao.skeptic.analyse.facts;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactsPack;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds a {@link FactsPack} by running all registered {@link FactProvider}s and assigning stable
 * IDs (F1, F2, ...) in a deterministic order.
 *
 * <p>Providers are the extension point for tiers 2-4 (FIN-2, IDX-1, ANA-2).
 */
public class FactsBuilder {
    private final List<FactProvider> providers;
    private final Clock clock;

    public FactsBuilder(List<FactProvider> providers, Clock clock) {
        this.providers = List.copyOf(providers);
        this.clock = clock;
    }

    /**
     * Builds a facts pack by running all providers against the given context. Facts are assigned
     * stable IDs (F1, F2, ...) in the order providers return them.
     */
    public FactsPack build(FactContext context) {
        List<Fact> allFacts = new ArrayList<>();
        int nextId = 1;

        for (FactProvider provider : providers) {
            List<Fact> facts = provider.provide(context);
            for (Fact fact : facts) {
                // Assign stable ID
                Fact numbered = new Fact(
                        "F" + nextId++, fact.kind(), fact.source(), fact.commit(), fact.title(), fact.payloadJson());
                allFacts.add(numbered);
            }
        }

        return new FactsPack(
                context.scope().pr(), context.scope().head(), context.diff().mergeBase(), clock.instant(), allFacts);
    }
}
