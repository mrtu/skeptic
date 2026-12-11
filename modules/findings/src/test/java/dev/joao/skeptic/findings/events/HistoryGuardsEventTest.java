package dev.joao.skeptic.findings.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.internal.events.EventBackfill;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.store.TestDatabase;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The history's guards of FIX-34: append-only against {@code INSERT OR REPLACE} (THR review T1-1), related anchors in
 * the snapshots (T1-2), a backfilled creation dated by its key (T1-3), and the proposals of a deleted finding lapsed
 * (T2-6).
 */
class HistoryGuardsEventTest {
    private final MutableClock clock = new MutableClock();
    private final UlidGenerator ids = new UlidGenerator(clock);
    private final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    private final DataSource dataSource = db.dataSource();
    private final JdbcClient jdbc = JdbcClient.create(dataSource);

    @AfterEach
    void close() {
        db.close();
    }

    private FindingKey finding(String fileId, String status) {
        FindingKey key = FindingKey.of(ids.next());
        History.seed(
                dataSource,
                rows -> rows.sql("""
                        INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin, status)
                        VALUES (?, 9, ?, 'W', 'WARNING', 'A title', 'FILE_ONLY', ?)
                        """)
                        .param(key.value())
                        .param(fileId)
                        .param(status)
                        .update());
        return key;
    }

    private List<FindingEvent> events(FindingKey key) {
        return FindingsModule.events(dataSource, ids).of(key, Optional.empty(), 20);
    }

    private void anchor(FindingKey key, int position, String role, int line) {
        History.seed(
                dataSource,
                EventOperation.EXPORTED,
                rows -> rows.sql("""
                        INSERT INTO finding_anchor (finding_key, position, commit_sha, path, side, line_start, line_end,
                            quoted_sha256, role, derived)
                        VALUES (?, ?, '1111111111111111111111111111111111111111', 'src/A.java', 'HEAD', ?, ?, 'h', ?, 0)
                        """)
                        .param(key.value())
                        .param(position)
                        .param(line)
                        .param(line)
                        .param(role)
                        .update());
    }

    @Test
    void insertOrReplaceCannotRewriteAnEventOrAMessage() {
        FindingKey key = finding("9-W1", "OPEN");
        FindingEvent created = events(key).getFirst();

        // The same id, and a new id on the same (finding, seq): each would delete the event it replaces
        assertThatThrownBy(() ->
                        jdbc.sql("""
                        INSERT OR REPLACE INTO finding_event (id, finding_key, pr_number, seq, at, actor_kind, operation,
                            refs_json)
                        VALUES (?, ?, 9, 7, '2026-01-01T00:00:00Z', 'SYSTEM', 'MERGED', '{}')
                        """).param(created.id()).param(key.value()).update())
                .hasMessageContaining("finding_event is append-only");
        assertThatThrownBy(() -> jdbc.sql("""
                        INSERT OR REPLACE INTO finding_event (id, finding_key, pr_number, seq, at, actor_kind, operation,
                            refs_json)
                        VALUES (?, ?, 9, ?, '2026-01-01T00:00:00Z', 'SYSTEM', 'MERGED', '{}')
                        """)
                        .param(ids.next())
                        .param(key.value())
                        .param(created.seq())
                        .update())
                .hasMessageContaining("finding_event is append-only");
        assertThat(events(key)).singleElement().isEqualTo(created);

        String message = ids.next();
        String insert = """
                INSERT OR REPLACE INTO thread_message (id, pr_number, finding_key, author, text, created_at)
                VALUES (?, 9, ?, 'USER', ?, '2026-01-01T00:00:00Z')
                """;
        History.seed(
                dataSource,
                EventOperation.MESSAGE_POSTED,
                rows -> rows.sql(insert)
                        .param(message)
                        .param(key.value())
                        .param("first")
                        .update());
        assertThatThrownBy(() -> History.seed(
                        dataSource,
                        EventOperation.MESSAGE_POSTED,
                        rows -> rows.sql(insert)
                                .param(message)
                                .param(key.value())
                                .param("rewritten")
                                .update()))
                .hasMessageContaining("thread_message is append-only");
        assertThat(jdbc.sql("SELECT text FROM thread_message WHERE id = ?")
                        .param(message)
                        .query(String.class)
                        .single())
                .isEqualTo("first");
    }

    @Test
    void aSnapshotHoldsTheRelatedAnchorsSoAddingOneIsAChange() {
        FindingKey key = finding("9-W1", "OPEN");
        anchor(key, 0, "PRIMARY", 5);

        anchor(key, 1, "RELATED", 12);

        FindingEvent evidence = events(key).getFirst();
        assertThat(evidence.before().map(FindingSnapshot::related)).contains(List.of());
        assertThat(evidence.after().map(FindingSnapshot::related))
                .hasValueSatisfying(related -> assertThat(related)
                        .singleElement()
                        .satisfies(a -> assertThat(a.lines().start()).isEqualTo(12)));
        assertThat(evidence.revertible()).isTrue();
        assertThat(evidence.after().flatMap(FindingSnapshot::anchor))
                .hasValueSatisfying(a -> assertThat(a.lines().start()).isEqualTo(5));
    }

    @Test
    void theProposalsOfADeletedFindingLapse() {
        FindingKey draft = finding("9-W1", "DRAFT");
        String proposal = ids.next();
        History.seed(
                dataSource,
                EventOperation.PROPOSAL_MADE,
                rows -> rows.sql("""
                        INSERT INTO pending_edit (id, pr_number, finding_key, kind, payload_json, created_by, created_at,
                            state, origin, proposed_by_job, rationale, basis_json)
                        VALUES (?, 9, ?, 'TEXT', '{"title":"t"}', 'agent', '2026-01-01T00:00:00Z', 'PROPOSED',
                            'AGENT_PROPOSAL', ?, 'why', '{}')
                        """)
                        .param(proposal)
                        .param(draft.value())
                        .param(ids.next())
                        .update());

        History.seed(
                dataSource,
                EventOperation.DRAFT_DISCARDED,
                rows -> rows.sql("DELETE FROM finding WHERE key = ?")
                        .param(draft.value())
                        .update());

        assertThat(jdbc.sql("SELECT state || ' ' || closed_reason FROM pending_edit WHERE id = ?")
                        .param(proposal)
                        .query(String.class)
                        .single())
                .isEqualTo("REPLACED the finding was removed, so this proposal lapsed");
    }

    @Test
    void aBackfilledCreationOfAFindingNoJobSubmittedIsDatedByItsKey() {
        TestDatabase legacy = TestDatabase.create();
        try {
            Flyway.configure()
                    .dataSource(legacy.dataSource())
                    .locations(FindingsModule.SCHEMA.location())
                    .table(FindingsModule.SCHEMA.historyTable())
                    .baselineOnMigrate(true)
                    .baselineVersion("0")
                    .target("11")
                    .load()
                    .migrate();
            JdbcClient old = JdbcClient.create(legacy.dataSource());
            FindingKey fileOnly = FindingKey.of(ids.next());
            old.sql("""
                            INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin, status)
                            VALUES (?, 9, '9-W3', 'W', 'WARNING', 'Only in a file', 'FILE_ONLY', 'OPEN')
                            """).param(fileOnly.value()).update();
            // Its first merged disposition is a later review's, and the migration later still
            clock.advance(Duration.ofDays(2));
            JobId later = JobId.of(ids.next());
            old.sql("""
                            INSERT INTO disposition (file_id, job_id, disposition, rationale, by, merged)
                            VALUES ('9-W3', ?, 'OPEN', 'still there', 'agent', 1)
                            """).param(later.value()).update();
            clock.advance(Duration.ofDays(2));
            Flyway.configure()
                    .dataSource(legacy.dataSource())
                    .locations(FindingsModule.SCHEMA.location())
                    .table(FindingsModule.SCHEMA.historyTable())
                    .target("12")
                    .load()
                    .migrate();

            EventBackfill.run(old, clock);

            FindingEvent created = FindingsModule.events(legacy.dataSource(), ids)
                    .of(fileOnly, Optional.empty(), 20)
                    .getLast();
            assertThat(created.operation()).isEqualTo(EventOperation.CREATED);
            assertThat(created.at()).isEqualTo(Ulid.timestamp(fileOnly.value()));
        } finally {
            legacy.close();
        }
    }
}
