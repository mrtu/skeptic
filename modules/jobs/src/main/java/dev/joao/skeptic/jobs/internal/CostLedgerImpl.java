package dev.joao.skeptic.jobs.internal;

import dev.joao.skeptic.jobs.CostLedger;
import java.math.BigDecimal;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Cost ledger implementation. The cap per PR head is the one given ({@code skeptic.cost-cap}), else 30 USD. Per-PR
 * caps can be configured via {@link #setCapFor}.
 */
public final class CostLedgerImpl implements CostLedger {

    /** DESIGN §5.6. */
    public static final BigDecimal DEFAULT_CAP = new BigDecimal("30.00");

    private final JdbcClient jdbc;
    private final BigDecimal cap;
    private final Map<Integer, BigDecimal> perPrCaps = new ConcurrentHashMap<>();

    public CostLedgerImpl(DataSource dataSource) {
        this(dataSource, DEFAULT_CAP);
    }

    /** @param cap the cumulative cap per PR head in USD, positive */
    public CostLedgerImpl(DataSource dataSource, BigDecimal cap) {
        if (cap.signum() <= 0) {
            throw new IllegalArgumentException("the cost cap must be positive: " + cap);
        }
        this.jdbc = JdbcClient.create(dataSource);
        this.cap = cap;
    }

    @Override
    public BigDecimal remainingBudget(OptionalInt prNumber, String headSha, BigDecimal maxPerCall) {
        if (prNumber.isEmpty()) {
            return maxPerCall; // Jobs not tied to a PR have no cumulative cap
        }

        BigDecimal cap = capFor(prNumber.getAsInt());
        BigDecimal spent = jdbc.sql("""
                        SELECT COALESCE(SUM(cost_usd), 0)
                        FROM cost_ledger
                        WHERE pr_number = ? AND head_sha = ?
                        """)
                .param(prNumber.getAsInt())
                .param(headSha)
                .query(BigDecimal.class)
                .single();

        BigDecimal remaining = cap.subtract(spent);
        return remaining.max(BigDecimal.ZERO);
    }

    @Override
    public BigDecimal defaultCap() {
        return cap;
    }

    @Override
    public BigDecimal capFor(int prNumber) {
        return perPrCaps.getOrDefault(prNumber, cap);
    }

    /**
     * Set a custom cap for a PR. Useful for high-cost reviews.
     */
    public void setCapFor(int prNumber, BigDecimal cap) {
        perPrCaps.put(prNumber, cap);
    }
}
