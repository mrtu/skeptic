package dev.joao.skeptic.analyse.internal.facts;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import java.util.List;
import java.util.Map;

/** Provides stack position facts. */
public class StackFactProvider implements FactProvider {

    @Override
    public List<Fact> provide(FactContext context) {
        PrContext prContext = context.snapshot().context();
        List<PrNumber> stackParents = prContext.stackParents();

        if (stackParents.isEmpty()) {
            return List.of(new Fact(
                    "F0",
                    FactKind.STACK,
                    FactSource.SNAPSHOT,
                    context.scope().head(),
                    "Not stacked",
                    JsonUtil.toJson(Map.of("stacked", false, "parents", List.of()))));
        }

        return List.of(new Fact(
                "F0",
                FactKind.STACK,
                FactSource.SNAPSHOT,
                context.scope().head(),
                "Stacked on " + stackParents.size() + " PR(s)",
                JsonUtil.toJson(Map.of(
                        "stacked",
                        true,
                        "parents",
                        stackParents.stream().map(PrNumber::value).toList()))));
    }
}
