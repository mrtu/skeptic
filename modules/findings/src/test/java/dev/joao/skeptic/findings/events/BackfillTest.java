package dev.joao.skeptic.findings.events;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.internal.events.EventBackfill;
import dev.joao.skeptic.store.SchemaMigrator;
import dev.joao.skeptic.store.TestDatabase;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The records kept before V12 become backfilled events (finding-threads §4.1): each finding's first submission or
 * merge, each pending edit's creation and closing, each merged disposition, {@code before} unknown. Once.
 */
class BackfillTest {
    private final MutableClock clock = new MutableClock(Instant.parse("2026-03-01T00:00:00Z"));
    private final UlidGenerator ids = new UlidGenerator(clock);
    private final TestDatabase db = TestDatabase.create();
    private final DataSource dataSource = db.dataSource();
    private final JdbcClient jdbc = JdbcClient.create(dataSource);

    private final JobId review = job();
    private final JobId export = job();
    private final FindingKey merged = key();
    private final FindingKey human = key();
    private final FindingKey fileOnly = key();
    private final EditId severity = edit();
    private final EditId undone = edit();
    private final EditId lapsed = edit();
    private final EditId add = edit();

    @AfterEach
    void close() {
        db.close();
    }

    private JobId job() {
        clock.advance(Duration.ofMinutes(1));
        return JobId.of(ids.next());
    }

    private FindingKey key() {
        return FindingKey.of(ids.next());
    }

    private EditId edit() {
        return EditId.of(ids.next());
    }

    private void migrateTo(String version) {
        Flyway.configure()
                .dataSource(dataSource)
                .locations(FindingsModule.SCHEMA.location())
                .table(FindingsModule.SCHEMA.historyTable())
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .target(version)
                .load()
                .migrate();
    }

    /** A store as THR-1 found it: a merged finding with edits and dispositions, a human one, one only in a file. */
    private void legacy() {
        migrateTo("11");
        finding(merged, "9-W1", "BOTH", "OPEN");
        finding(human, "9-W2", "HUMAN", "OPEN");
        finding(fileOnly, "9-W3", "FILE_ONLY", "OPEN");
        jdbc.sql("""
                        INSERT INTO finding_submission (job_id, file_id, position, finding_key, submission_json)
                        VALUES (?, '9-W1', 1, ?, '{}')
                        """).param(review.value()).param(merged.value()).update();
        pendingEdit(severity, merged, "SEVERITY", "EXPORTED", export.value(), "2026-03-02T10:00:00Z", null);
        pendingEdit(undone, merged, "TEXT", "UNDONE", "maria", "2026-03-02T11:00:00Z", null);
        pendingEdit(lapsed, merged, "VOID", "REPLACED", export.value(), "2026-03-02T12:00:00Z", "9-W1 was fixed");
        pendingEdit(add, human, "ADD", "EXPORTED", export.value(), "2026-03-02T13:00:00Z", null);
        disposition("9-W1", review, "agent", 1);
        disposition("9-W1", export, "human", 1);
        disposition("9-W3", job(), "agent", 0);
    }

    private void finding(FindingKey key, String fileId, String origin, String status) {
        jdbc.sql("""
                        INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin, status)
                        VALUES (?, 9, ?, 'W', 'WARNING', ?, ?, ?)
                        """)
                .param(key.value())
                .param(fileId)
                .param("Title of " + fileId)
                .param(origin)
                .param(status)
                .update();
    }

    private void pendingEdit(
            EditId id, FindingKey key, String kind, String state, String closedBy, String closedAt, String reason) {
        jdbc.sql("""
                        INSERT INTO pending_edit (id, pr_number, finding_key, kind, payload_json, created_by, created_at,
                            state, exported_by_job, closed_by, closed_at, closed_reason)
                        VALUES (?, 9, ?, ?, '{}', 'joao', '2026-03-02T09:00:00Z', ?, ?, ?, ?, ?)
                        """)
                .param(id.value())
                .param(key.value())
                .param(kind)
                .param(state)
                .param(state.equals("EXPORTED") ? closedBy : null)
                .param(closedBy)
                .param(closedAt)
                .param(reason)
                .update();
    }

    private void disposition(String fileId, JobId job, String by, int isMerged) {
        jdbc.sql("""
                        INSERT INTO disposition (file_id, job_id, disposition, rationale, by, merged)
                        VALUES (?, ?, 'OPEN', 'still there', ?, ?)
                        """).param(fileId).param(job.value()).param(by).param(isMerged).update();
    }

    private List<FindingEvent> events(FindingKey key) {
        return FindingsModule.events(dataSource, ids)
                .of(key, Optional.empty(), 50)
                .reversed();
    }

    private int count() {
        return jdbc.sql("SELECT COUNT(*) FROM finding_event")
                .query(Integer.class)
                .single();
    }

    @Test
    void theMigrationBackfillsTheRecordsOnce() {
        legacy();
        migrateTo("12");
        assertThat(count()).as("V12 only creates the log").isZero();

        int written = EventBackfill.run(jdbc, clock);

        assertThat(written).isEqualTo(count()).isEqualTo(12);
        assertThat(EventBackfill.run(jdbc, clock)).isZero();
        assertThat(count()).isEqualTo(12);

        List<FindingEvent> history = events(merged);
        assertThat(history).allSatisfy(e -> {
            assertThat(e.backfilled()).isTrue();
            assertThat(e.before()).isEmpty();
            assertThat(e.reason()).hasValueSatisfying(r -> assertThat(r).startsWith(EventBackfill.REASON));
        });
        assertThat(history)
                .extracting(FindingEvent::operation)
                .containsExactly(
                        EventOperation.CREATED,
                        EventOperation.MERGED,
                        EventOperation.EXPORTED,
                        EventOperation.EDIT_MADE,
                        EventOperation.EDIT_MADE,
                        EventOperation.EDIT_MADE,
                        EventOperation.EXPORTED,
                        EventOperation.EDIT_UNDONE,
                        EventOperation.LAPSED);
        assertThat(history).extracting(FindingEvent::seq).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9);
        FindingEvent created = history.getFirst();
        assertThat(created.actor()).isEqualTo(Actor.reviewJob(review));
        assertThat(created.at()).isEqualTo(dev.joao.skeptic.core.id.Ulid.timestamp(review.value()));
        assertThat(created.after().map(FindingSnapshot::title)).contains("Title of 9-W1");
        assertThat(history.get(1).actor()).isEqualTo(Actor.reviewJob(review));
        assertThat(history.get(2).actor()).isEqualTo(Actor.exportJob(export));
        assertThat(history.get(3).actor()).isEqualTo(Actor.user("joao"));
        assertThat(history.get(7).actor()).isEqualTo(Actor.user("maria"));
        assertThat(history.get(7).refs().edit()).contains(undone);
        assertThat(history.get(8).actor()).isEqualTo(Actor.exportJob(export));
        assertThat(history.get(8).reason())
                .hasValueSatisfying(r -> assertThat(r).endsWith("9-W1 was fixed"));

        assertThat(events(human))
                .extracting(FindingEvent::operation)
                .containsExactly(EventOperation.CREATED, EventOperation.EXPORTED);
        assertThat(events(human).getFirst().actor()).isEqualTo(Actor.user("joao"));
        assertThat(events(fileOnly)).singleElement().satisfies(e -> {
            assertThat(e.operation()).isEqualTo(EventOperation.CREATED);
            assertThat(e.actor()).isEqualTo(Actor.system());
            // Dated by its key, made when the row was, not by the migration's clock (THR review T1-3)
            assertThat(e.at()).isEqualTo(dev.joao.skeptic.core.id.Ulid.timestamp(fileOnly.value()));
            assertThat(e.at()).isBefore(clock.instant());
        });
    }

    @Test
    void flywayRunsTheBackfillAfterV12() {
        legacy();

        SchemaMigrator.migrate(dataSource, List.of(FindingsModule.SCHEMA));

        assertThat(jdbc.sql("SELECT success FROM flyway_findings WHERE version = '13'")
                        .query(Boolean.class)
                        .single())
                .isTrue();
        assertThat(count()).isEqualTo(12);
        assertThat(events(merged)).allSatisfy(e -> assertThat(e.backfilled()).isTrue());
    }
}
