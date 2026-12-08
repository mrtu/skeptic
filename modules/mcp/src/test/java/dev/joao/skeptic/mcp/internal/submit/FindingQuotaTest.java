package dev.joao.skeptic.mcp.internal.submit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The per-job finding cap, counted in distinct ids and started from what is stored (wave 3 review, F3-5). */
class FindingQuotaTest {
    private static JobId job(int n) {
        return JobId.of(String.format("01JDTEST%018d", n));
    }

    private static FindingFileId id(int n) {
        return new FindingFileId(PrNumber.of(101), Severity.WARNING, n);
    }

    @Test
    void distinctIdsTakeSlotsAndAResubmissionDoesNot() {
        FindingQuota quota = new FindingQuota(2, j -> Set.of());

        assertThat(quota.admit(job(1), id(1))).isEqualTo(FindingQuota.Admission.NEW);
        assertThat(quota.admit(job(1), id(1))).isEqualTo(FindingQuota.Admission.KNOWN);
        assertThat(quota.admit(job(1), id(2))).isEqualTo(FindingQuota.Admission.NEW);
        assertThat(quota.admit(job(1), id(3))).isEqualTo(FindingQuota.Admission.FULL);
        assertThat(quota.admit(job(1), id(2)))
                .as("a full job may still replace")
                .isEqualTo(FindingQuota.Admission.KNOWN);
        assertThat(quota.admit(job(2), id(3))).as("each job has its own slots").isEqualTo(FindingQuota.Admission.NEW);
    }

    @Test
    void aForgottenIdGivesItsSlotBack() {
        FindingQuota quota = new FindingQuota(1, j -> Set.of());

        assertThat(quota.admit(job(1), id(1))).isEqualTo(FindingQuota.Admission.NEW);
        quota.forget(job(1), id(1));
        assertThat(quota.admit(job(1), id(2))).isEqualTo(FindingQuota.Admission.NEW);
        assertThat(quota.admit(job(1), id(3))).isEqualTo(FindingQuota.Admission.FULL);
        quota.forget(job(9), id(1));
    }

    @Test
    void aJobsCountStartsFromWhatIsStoredOnce() {
        AtomicInteger reads = new AtomicInteger();
        FindingQuota quota = new FindingQuota(3, j -> {
            reads.incrementAndGet();
            return Set.of(id(8), id(9));
        });

        assertThat(quota.admit(job(1), id(1))).isEqualTo(FindingQuota.Admission.NEW);
        assertThat(quota.admit(job(1), id(2))).isEqualTo(FindingQuota.Admission.FULL);
        assertThat(reads).hasValue(1);
        assertThat(new FindingQuota(3, j -> Set.of(id(7), id(8), id(9))).admit(job(1), id(1)))
                .isEqualTo(FindingQuota.Admission.FULL);
    }

    @Test
    void anIdStoredBeforeTheRestartIsKnown() {
        // F7-4: 150 stored, 50 of them resubmitted after a restart, then 50 new ones fill the job to 200
        java.util.Set<FindingFileId> stored = new java.util.HashSet<>();
        for (int n = 1; n <= 150; n++) {
            stored.add(id(n));
        }
        FindingQuota quota = new FindingQuota(200, j -> stored);

        for (int n = 1; n <= 50; n++) {
            assertThat(quota.admit(job(1), id(n))).isEqualTo(FindingQuota.Admission.KNOWN);
        }
        for (int n = 151; n <= 200; n++) {
            assertThat(quota.admit(job(1), id(n))).as("id %s", n).isEqualTo(FindingQuota.Admission.NEW);
        }
        assertThat(quota.admit(job(1), id(201))).isEqualTo(FindingQuota.Admission.FULL);
        // A stored id is never forgotten: the handler only gives back slots of new ids
        assertThat(stored).hasSize(150);
    }

    @Test
    void onlyTheMostRecentJobsAreRememberedAndAForgottenJobIsReadAgain() {
        AtomicInteger reads = new AtomicInteger();
        FindingQuota quota = new FindingQuota(1, j -> {
            reads.incrementAndGet();
            return Set.of();
        });
        for (int i = 0; i <= FindingQuota.JOBS; i++) {
            assertThat(quota.admit(job(i), id(1))).isEqualTo(FindingQuota.Admission.NEW);
        }
        assertThat(reads).hasValue(FindingQuota.JOBS + 1);

        // job 0 was the least recently used: its count was dropped and is read from the store again
        assertThat(quota.admit(job(0), id(2))).isEqualTo(FindingQuota.Admission.NEW);
        assertThat(reads).hasValue(FindingQuota.JOBS + 2);
        assertThat(quota.admit(job(FindingQuota.JOBS), id(2))).isEqualTo(FindingQuota.Admission.FULL);
    }

    @Test
    void theDefaultCapIs200AndACapBelowOneIsRefused() {
        assertThat(FindingQuota.DEFAULT_MAX_PER_JOB).isEqualTo(200);
        assertThat(new FindingQuota(7, j -> Set.of()).max()).isEqualTo(7);
        assertThatThrownBy(() -> new FindingQuota(0, j -> Set.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
