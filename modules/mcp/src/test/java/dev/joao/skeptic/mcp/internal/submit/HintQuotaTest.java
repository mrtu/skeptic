package dev.joao.skeptic.mcp.internal.submit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobId;
import org.junit.jupiter.api.Test;

/** The per-job hint cap and its bounded memory (wave 2b review, MCP-2 M4). */
class HintQuotaTest {
    private static JobId job(int n) {
        return JobId.of(String.format("01JDTEST%018d", n));
    }

    @Test
    void eachJobHasItsOwnSlots() {
        HintQuota quota = new HintQuota(2);

        assertThat(quota.take(job(1))).isTrue();
        assertThat(quota.take(job(1))).isTrue();
        assertThat(quota.take(job(1))).isFalse();
        assertThat(quota.take(job(2))).isTrue();
    }

    @Test
    void aSlotGivenBackCanBeTakenAgain() {
        HintQuota quota = new HintQuota(1);

        assertThat(quota.take(job(1))).isTrue();
        quota.giveBack(job(1));
        assertThat(quota.take(job(1))).isTrue();
        assertThat(quota.take(job(1))).isFalse();
    }

    @Test
    void onlyTheMostRecentJobsAreRemembered() {
        HintQuota quota = new HintQuota(1);
        assertThat(quota.take(job(0))).isTrue();
        for (int i = 1; i <= HintQuota.JOBS; i++) {
            assertThat(quota.take(job(i))).isTrue();
        }

        // Job 0 is the least recently used of JOBS + 1 jobs, so its count was dropped
        assertThat(quota.take(job(0))).isTrue();
        assertThat(quota.take(job(HintQuota.JOBS))).isFalse();
    }

    @Test
    void aJobsCountStartsFromWhatIsStoredSoARestartDoesNotResetIt() {
        // F3-5: a new process (a restart) used to start every job at zero
        assertThat(new HintQuota(3, j -> 3).take(job(1))).isFalse();

        HintQuota quota = new HintQuota(3, j -> 2);
        assertThat(quota.take(job(1))).isTrue();
        assertThat(quota.take(job(1))).isFalse();
    }

    @Test
    void theStoredCountIsReadOncePerJobAndAFullJobStaysFull() {
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        HintQuota quota = new HintQuota(2, j -> {
            reads.incrementAndGet();
            return 2;
        });

        assertThat(quota.take(job(1))).isFalse();
        assertThat(quota.take(job(1))).isFalse();
        assertThat(reads).hasValue(1);
        quota.giveBack(job(1));
        assertThat(quota.take(job(1))).isTrue();
        assertThat(quota.take(job(1))).isFalse();
    }

    @Test
    void aCapBelowOneIsRefused() {
        assertThatThrownBy(() -> new HintQuota(0)).isInstanceOf(IllegalArgumentException.class);
    }
}
