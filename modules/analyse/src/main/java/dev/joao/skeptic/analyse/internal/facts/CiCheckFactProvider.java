package dev.joao.skeptic.analyse.internal.facts;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.pr.CiCheck;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Provides CI check facts with failing job names and log excerpts. */
public class CiCheckFactProvider implements FactProvider {

    @Override
    public List<Fact> provide(FactContext context) {
        List<Fact> facts = new ArrayList<>();

        for (CiCheck check : context.snapshot().context().ciChecks()) {
            facts.add(new Fact(
                    "F0",
                    FactKind.CI_CHECK,
                    FactSource.SNAPSHOT,
                    context.scope().head(),
                    check.name() + ": " + check.status(),
                    JsonUtil.toJson(Map.of(
                            "name", check.name(),
                            "status", check.status(),
                            "failingJobs", check.failingJobs(),
                            "logExcerpts", check.logExcerpts()))));
        }

        return facts;
    }
}
