package dev.joao.skeptic.jobs;

import java.math.BigDecimal;
import java.util.OptionalInt;

/**
 * Tracks AI job costs per PR head, enforcing the cumulative cap (DESIGN §5.6). The cap is given to
 * {@code JobsModule.costLedger}, 30 USD by default.
 */
public interface CostLedger {

    /**
     * Remaining budget for this PR head, capped at the given maximum.
     *
     * @param prNumber PR number, absent for jobs not tied to a PR
     * @param headSha head SHA
     * @param maxPerCall maximum cost for one call, used as the default when no spend exists yet
     * @return remaining budget in USD
     */
    BigDecimal remainingBudget(OptionalInt prNumber, String headSha, BigDecimal maxPerCall);

    /**
     * The cap per PR head the ledger was built with.
     */
    BigDecimal defaultCap();

    /**
     * Configured cap for a PR, or the default.
     */
    BigDecimal capFor(int prNumber);
}
