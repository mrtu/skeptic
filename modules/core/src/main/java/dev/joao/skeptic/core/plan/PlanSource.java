package dev.joao.skeptic.core.plan;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.Optional;

/**
 * The plan produced by {@code analyse}. Empty when analysis has not run for that head.
 *
 * <p>Implementation: {@code analyse} (through {@code workflows}). Fake: {@code StubPlanSource}.
 */
public interface PlanSource {
    Optional<Plan> plan(PrNumber pr, CommitSha head);
}
