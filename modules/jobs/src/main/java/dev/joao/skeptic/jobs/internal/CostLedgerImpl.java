package dev.joao.skeptic.jobs.internal;

import dev.joao.skeptic.jobs.CostLedger;
import java.math.BigDecimal;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Cost ledger implementation. Default cap: 30 USD. Per-PR caps can be configured via {@link #setCapFor}.
 */
public final class CostLedgerImpl implements CostLedger {

    private static final BigDecimal DEFAULT_CAP = new BigDecimal("30.00");
    private final JdbcClient jdbc;
    private final Map<Integer, BigDecimal> perPrCaps = new ConcurrentHashMap<>();

    public CostLedgerImpl(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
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
        return DEFAULT_CAP;
    }

    @Override
    public BigDecimal capFor(int prNumber) {
        return perPrCaps.getOrDefault(prNumber, DEFAULT_CAP);
    }

    /**
     * Set a custom cap for a PR. Useful for high-cost reviews.
     */
    public void setCapFor(int prNumber, BigDecimal cap) {
        perPrCaps.put(prNumber, cap);
    }
}
