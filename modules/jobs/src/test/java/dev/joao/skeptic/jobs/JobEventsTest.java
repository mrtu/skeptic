package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.time.Duration;
import java.util.OptionalLong;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JobEventsTest {

    private TestDatabase db;
    private MutableClock clock;
    private JobEventsImpl events;
    private JobId jobId;

    @BeforeEach
    void setUp() {
        db = TestDatabase.create(JobsModule.SCHEMA);
        clock = new MutableClock();
        events = new JobEventsImpl(db.dataSource(), clock);
        jobId = JobId.of(new UlidGenerator(clock, new Random(42)).next());

        // Insert a job
        db.jdbc()
                .sql("""
                        INSERT INTO job (id, type, params_json, params_hash, status, priority, created_at)
                        VALUES (?, 'SYNC', '{}', 'hash', 'QUEUED', 1, ?)
                        """)
                .param(jobId.value())
                .param(clock.instant().toString())
                .update();
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    @Test
    void emits_event() {
        JobEvent event = events.emit(jobId, "started", "Job started");

        assertThat(event.job()).isEqualTo(jobId);
        assertThat(event.sequence()).isEqualTo(1);
        assertThat(event.type()).isEqualTo("started");
        assertThat(event.summary()).isEqualTo("Job started");
        assertThat(event.at()).isEqualTo(clock.instant());
    }

    @Test
    void sequences_events_per_job() {
        JobEvent e1 = events.emit(jobId, "queued", "Queued");
        JobEvent e2 = events.emit(jobId, "started", "Started");
        JobEvent e3 = events.emit(jobId, "completed", "Completed");

        assertThat(e1.sequence()).isEqualTo(1);
        assertThat(e2.sequence()).isEqualTo(2);
        assertThat(e3.sequence()).isEqualTo(3);
    }

    @Test
    void events_for_different_jobs_have_independent_sequences() {
        JobId job2 = JobId.of(new UlidGenerator(clock, new Random(43)).next());

        db.jdbc().sql("""
                        INSERT INTO job (id, type, params_json, params_hash, status, priority, created_at)
                        VALUES (?, 'SYNC', '{}', 'hash', 'QUEUED', 1, ?)
                        """).param(job2.value()).param(clock.instant().toString()).update();

        events.emit(jobId, "event1", "Event 1");
        JobEvent job2Event = events.emit(job2, "event1", "Event 1");
        events.emit(jobId, "event2", "Event 2");

        assertThat(job2Event.sequence()).isEqualTo(1);
    }

    @Test
    void records_trace_offset() {
        JobEvent event = events.emit(jobId, "tool-use", "Called tool", OptionalLong.of(1234));

        assertThat(event.traceOffset()).hasValue(1234);

        Long offset = db.jdbc()
                .sql("SELECT trace_offset FROM job_event WHERE job_id = ? AND sequence = ?")
                .param(jobId.value())
                .param(event.sequence())
                .query(Long.class)
                .single();

        assertThat(offset).isEqualTo(1234);
    }

    @Test
    void events_persisted_to_database() {
        clock.advance(Duration.ofMinutes(1));
        events.emit(jobId, "started", "Started");

        clock.advance(Duration.ofMinutes(2));
        events.emit(jobId, "completed", "Completed");

        int count = db.jdbc()
                .sql("SELECT COUNT(*) FROM job_event WHERE job_id = ?")
                .param(jobId.value())
                .query(Integer.class)
                .single();

        assertThat(count).isEqualTo(2);
    }

    @Test
    void listener_receives_events() {
        JobEvent[] received = new JobEvent[1];

        events.addListener(event -> received[0] = event);

        JobEvent event = events.emit(jobId, "test", "Test event");

        assertThat(received[0]).isEqualTo(event);
    }

    @Test
    void listener_can_be_removed() {
        JobEvent[] received = new JobEvent[1];

        JobEventsImpl.JobEventListener listener = event -> received[0] = event;
        events.addListener(listener);
        events.removeListener(listener);

        events.emit(jobId, "test", "Test event");

        assertThat(received[0]).isNull();
    }

    @Test
    void listenersHearOfAnEventInATransactionOnlyAfterTheCommit() {
        java.util.List<JobEvent> heard = new java.util.concurrent.CopyOnWriteArrayList<>();
        events.subscribe(heard::add);
        var transactions = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.dataSource()));

        transactions.executeWithoutResult(status -> {
            events.emit(jobId, "succeeded", "done");
            assertThat(heard).isEmpty();
        });
        assertThat(heard).extracting(JobEvent::type).containsExactly("succeeded");

        transactions.executeWithoutResult(status -> {
            events.emit(jobId, "failed", "rolled back");
            status.setRollbackOnly();
        });
        assertThat(heard).extracting(JobEvent::type).containsExactly("succeeded");
        assertThat(events.after(jobId, 0)).extracting(JobEvent::type).containsExactly("succeeded");
    }

    @Test
    void latestReturnsTheLastEventsInOrder() {
        for (int i = 1; i <= 5; i++) {
            events.emit(jobId, "e" + i, "event " + i);
        }

        assertThat(events.latest(jobId, 3)).extracting(JobEvent::sequence).containsExactly(3L, 4L, 5L);
        assertThat(events.latest(jobId, 10)).hasSize(5);
        assertThat(events.latest(jobId, 0)).isEmpty();
    }
}
