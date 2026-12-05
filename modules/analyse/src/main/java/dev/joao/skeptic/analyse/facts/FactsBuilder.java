package dev.joao.skeptic.analyse.facts;

import dev.joao.skeptic.analyse.internal.facts.CiCheckFactProvider;
import dev.joao.skeptic.analyse.internal.facts.ConfigKeyFactProvider;
import dev.joao.skeptic.analyse.internal.facts.DependencyChangeFactProvider;
import dev.joao.skeptic.analyse.internal.facts.FileClassFactProvider;
import dev.joao.skeptic.analyse.internal.facts.MigrationFactProvider;
import dev.joao.skeptic.analyse.internal.facts.PriorFindingsFactProvider;
import dev.joao.skeptic.analyse.internal.facts.SchemaChangeFactProvider;
import dev.joao.skeptic.analyse.internal.facts.SizeFactProvider;
import dev.joao.skeptic.analyse.internal.facts.StackFactProvider;
import dev.joao.skeptic.analyse.internal.facts.TextSignalFactProvider;
import dev.joao.skeptic.analyse.internal.facts.ThreadsFactProvider;
import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.finding.FindingQuery;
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
     * A builder with every tier 1 provider (DESIGN §6.7), in the order their facts are numbered.
     *
     * @param findings prior findings, for the {@code prior-findings} kind
     */
    public static FactsBuilder tier1(FindingQuery findings, Clock clock) {
        return new FactsBuilder(
                List.of(
                        new SizeFactProvider(),
                        new FileClassFactProvider(),
                        new CiCheckFactProvider(),
                        new ThreadsFactProvider(),
                        new StackFactProvider(),
                        new DependencyChangeFactProvider(),
                        new MigrationFactProvider(),
                        new ConfigKeyFactProvider(),
                        new SchemaChangeFactProvider(),
                        new TextSignalFactProvider(),
                        new PriorFindingsFactProvider(findings)),
                clock);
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
