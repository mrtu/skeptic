package dev.joao.skeptic.workflows.carry;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A carry forward is the carry job's in the findings' history (THR-1's request, done in THR-4): its re-mapping is a
 * {@code CARRIED_FORWARD} (or {@code REANCHORED}) by the carry job, never a {@code MERGED} by Skeptic.
 */
class CarryActorsTest {
    @TempDir
    Path temp;

    private CarryHarness harness;

    @BeforeEach
    void setUp() throws Exception {
        harness = new CarryHarness(temp);
    }

    @AfterEach
    void tearDown() {
        harness.close();
    }

    @Test
    void aCarrysReMappingIsMadeByTheCarryJob() {
        JobId job = harness.carryJob();

        CarryOutcome outcome = harness.handler().carry(job, "{}", new CarryContext());

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        List<FindingEvent> carried =
                harness.db.jdbc().sql("SELECT key FROM finding").query(String.class).list().stream()
                        .flatMap(key -> FindingsModule.events(harness.db.dataSource(), harness.ids)
                                .of(FindingKey.of(key), Optional.empty(), 100)
                                .stream())
                        .filter(e -> e.actor().id().equals(Optional.of(job.value())))
                        .toList();
        assertThat(carried).isNotEmpty().allSatisfy(e -> {
            assertThat(e.actor()).isEqualTo(Actor.carryJob(job));
            assertThat(e.operation()).isIn(Set.of(EventOperation.CARRIED_FORWARD, EventOperation.REANCHORED));
        });
    }
}
