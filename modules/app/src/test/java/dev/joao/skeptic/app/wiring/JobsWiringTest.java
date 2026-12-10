package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.jobs.CostLedger;
import dev.joao.skeptic.jobs.Downtime;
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

    @Autowired
    @Qualifier("jobEventPrune")
    DailyTask prune;

    /**
     * Wave UXa review, UX4-7: nothing pruned {@code job_event}. The step events of jobs ended 30 days ago are pruned
     * daily, and every kind the API and the history read later is kept.
     */
    @Test
    void theJobEventPruneRunsDailyAndKeepsWhatIsReadLater() {
        assertThat(prune.isRunning()).isTrue();
        assertThat(prune.period()).isEqualTo(Duration.ofDays(1));
        assertThat(JobsWiring.EVENTS_KEPT).isEqualTo(Duration.ofDays(30));
        assertThat(JobsWiring.EVENTS_KEPT_FOR_GOOD)
                .contains("export-outcome", "export-skipped", "review-outcome", "review-file", "carry-outcome")
                .contains(dev.joao.skeptic.app.api.prs.ReviewHistory.LOG_ENTRY_EVENT)
                .doesNotContain("tool-use", "tool-result", "usage", "text");
    }

    @Test
    void theRunDirectoryCleanupRunsDaily() {
        assertThat(cleanup.isRunning()).isTrue();
        assertThat(cleanup.period()).isEqualTo(Duration.ofDays(1));
    }

    @Autowired
    Downtime downtime;

    @Autowired
    JobsWiring.DowntimeTicker downtimeTicker;

    /**
     * JOB-2: the app checks the Mac's down time on its monotonic clock, {@code System.nanoTime()}, while it runs, and
     * the queue measures run time on it. Skeptic never keeps the Mac awake: nothing here asserts power.
     */
    @Test
    void theDownTimeIsCheckedOnTheMonotonicClockWhileTheAppRuns() {
        assertThat(downtimeTicker.isRunning()).isTrue();
        assertThat(JobsWiring.DOWNTIME_TICK).isEqualTo(Duration.ofSeconds(10));
        long before = System.nanoTime();
        long reading = downtime.nanos();
        assertThat(reading).isBetween(before, System.nanoTime());
    }
}
