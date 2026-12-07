package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.jobs.CostLedger;
import java.time.Duration;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * F5-5: the ledger's cap per PR head is {@code skeptic.cost-cap} (5.00 in the test profile), not its built-in 30.
 * And FIX-9's run-directory cleanup is scheduled once a day while the app runs.
 */
@SpringBootTest
@ActiveProfiles("test")
class JobsWiringTest {

    @Autowired
    CostLedger ledger;

    @Autowired
    @Qualifier("runDirectoryCleanup")
    DailyTask cleanup;

    @Test
    void theCostCapIsTheConfiguredOne() {
        assertThat(ledger.defaultCap()).isEqualByComparingTo("5.00");
        assertThat(ledger.capFor(1)).isEqualByComparingTo("5.00");
        assertThat(ledger.remainingBudget(OptionalInt.of(1), "a".repeat(40), new java.math.BigDecimal("50")))
                .as("a call's budget is capped by what is left of the PR's cap")
                .isEqualByComparingTo("5.00");
    }

    @Test
    void theRunDirectoryCleanupRunsDaily() {
        assertThat(cleanup.isRunning()).isTrue();
        assertThat(cleanup.period()).isEqualTo(Duration.ofDays(1));
    }
}
