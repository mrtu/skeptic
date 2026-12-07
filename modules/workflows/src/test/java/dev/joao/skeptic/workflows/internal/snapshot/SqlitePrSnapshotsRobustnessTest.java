package dev.joao.skeptic.workflows.internal.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** W7: a snapshot is saved whole or not at all, and snapshots order by time, not by timestamp text. */
final class SqlitePrSnapshotsRobustnessTest {

    private static final PrNumber PR = PrNumber.of(101);

    private final TestDatabase db = TestDatabase.create(WorkflowsModule.SCHEMA);
    private final SqlitePrSnapshots store = new SqlitePrSnapshots(db.dataSource());

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void aFailedHeadInsertLeavesNoPrRow() {
        db.jdbc()
                .sql("CREATE TRIGGER refuse_head BEFORE INSERT ON pr_head BEGIN SELECT RAISE(ABORT, 'refused'); END")
                .update();

        assertThatThrownBy(() -> store.save(snapshot('a', "2026-01-01T10:00:00Z", "First")))
                .hasMessageContaining("refused");

        assertThat(db.jdbc().sql("SELECT count(*) FROM pr").query(Integer.class).single())
                .isZero();
        assertThat(store.list()).isEmpty();
    }

    @Test
    void aFailedHeadUpdateKeepsThePreviousTitle() {
        store.save(snapshot('a', "2026-01-01T10:00:00Z", "First"));
        db.jdbc()
                .sql("CREATE TRIGGER refuse_head BEFORE INSERT ON pr_head BEGIN SELECT RAISE(ABORT, 'refused'); END")
                .update();

        assertThatThrownBy(() -> store.save(snapshot('b', "2026-01-02T10:00:00Z", "Second")));

        assertThat(db.jdbc()
                        .sql("SELECT title FROM pr WHERE pr = ?")
                        .param(PR.value())
                        .query(String.class)
                        .single())
                .isEqualTo("First");
    }

    @Test
    void aFractionalSecondSortsAfterTheWholeSecond() {
        // Instant.toString() drops a zero fraction: "...:00Z" sorts after "...:00.5Z" as text
        store.save(snapshot('a', "2026-01-01T10:00:00Z", "Earlier"));
        store.save(snapshot('b', "2026-01-01T10:00:00.500Z", "Later"));
        store.save(snapshot('c', "2026-01-01T09:59:59.999999999Z", "Earliest"));

        assertThat(store.latest(PR).orElseThrow().title()).isEqualTo("Later");
        assertThat(store.history(PR)).extracting(PrSnapshot::title).containsExactly("Later", "Earlier", "Earliest");
    }

    @Test
    void epochNanosKeepsEveryDigit() {
        assertThat(SqlitePrSnapshots.epochNanos(Instant.parse("1970-01-01T00:00:01.000000002Z")))
                .isEqualTo(1_000_000_002L);
        assertThat(SqlitePrSnapshots.epochNanos(Instant.parse("2026-12-04T10:00:00.5Z")))
                .isEqualTo(1_796_378_400_500_000_000L);
    }

    private static PrSnapshot snapshot(char head, String syncedAt, String title) {
        CommitSha mergeBase = CommitSha.of("0".repeat(40));
        PrContext context = new PrContext(
                PR, title, "octocat", "", "OPEN", "master", mergeBase, List.of(), List.of(), List.of(), List.of());
        return new PrSnapshot(
                PR,
                title,
                "octocat",
                "https://github.com/example/repo/pull/101",
                "master",
                CommitSha.of(String.valueOf(head).repeat(40)),
                mergeBase,
                CommitSha.of("9".repeat(40)),
                Instant.parse(syncedAt),
                context);
    }
}
