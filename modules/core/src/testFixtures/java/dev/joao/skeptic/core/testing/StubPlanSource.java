package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.PlanSource;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Returns plans put into it. */
public final class StubPlanSource implements PlanSource {
    private final Map<String, Plan> plans = new ConcurrentHashMap<>();

    public StubPlanSource put(Plan plan) {
        plans.put(key(plan.pr(), plan.head()), plan);
        return this;
    }

    @Override
    public Optional<Plan> plan(PrNumber pr, CommitSha head) {
        return Optional.ofNullable(plans.get(key(pr, head)));
    }

    private static String key(PrNumber pr, CommitSha head) {
        return pr + "@" + head;
    }
}
