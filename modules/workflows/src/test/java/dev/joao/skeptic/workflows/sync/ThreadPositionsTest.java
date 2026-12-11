package dev.joao.skeptic.workflows.sync;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.annotation.ThreadPosition;
import dev.joao.skeptic.workflows.internal.sync.SnapshotParser;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import dev.joao.skeptic.workflows.internal.sync.ThreadPositions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Sync keeps where GitHub has each thread (REF-1): outdated as {@code pr_context.sh} prints it today, and GitHub's
 * commit and side once it prints them, under the ids the snapshot gives the same threads.
 */
public class ThreadPositionsTest {

    static final PrNumber PR = PrNumber.of(101);
    static final CommitSha HEAD = CommitSha.of("1".repeat(40));
    static final CommitSha HEAD_2 = CommitSha.of("2".repeat(40));
    static final String ORIGINAL = "a".repeat(40);

    static final String JSON = """
            {"pr": 101, "title": "t", "url": "u", "author": "alice", "state": "OPEN", "base_ref": "master",
             "review_threads": [
               {"resolved": false, "outdated": false, "author": "bob", "path": "src/A.java", "line": 12,
                "snippet": "Is this safe?"},
               {"resolved": false, "outdated": true, "author": "carol", "path": "src/A.java", "line": 3,
                "snippet": "Old", "original_commit": "%s", "side": "LEFT"},
               {"resolved": true, "author": "dan", "path": "", "line": null, "snippet": "On the PR",
                "commit": "not-a-sha", "side": "UP"},
               {"resolved": false, "outdated": false, "author": "erin", "path": "src/B.java", "line": 4,
                "snippet": "Right", "commit": "%s", "original_commit": "%s", "side": "RIGHT"}
             ]}
            """.formatted(ORIGINAL, "b".repeat(40), ORIGINAL);

    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA);

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void readsOutdatedAndGitHubsCommitAndSideWhenTheScriptPrintsThem() {
        List<ThreadPosition> positions = ThreadPositions.parse(JSON);

        assertThat(positions)
                .containsExactly(
                        new ThreadPosition("thread-1", false, Optional.empty(), Optional.empty()),
                        new ThreadPosition(
                                "thread-2", true, Optional.of(CommitSha.of(ORIGINAL)), Optional.of(Side.BASE)),
                        new ThreadPosition("thread-3", false, Optional.empty(), Optional.empty()),
                        new ThreadPosition(
                                "thread-4", false, Optional.of(CommitSha.of("b".repeat(40))), Optional.of(Side.HEAD)));
    }

    @Test
    void theIdsAreTheOnesTheSnapshotGivesTheSameThreads() {
        PrSnapshot snapshot =
                SnapshotParser.parse(JSON, PR, "master", HEAD, HEAD, HEAD, Instant.parse("2026-12-11T10:00:00Z"));

        assertThat(ThreadPositions.parse(JSON))
                .extracting(ThreadPosition::threadId)
                .containsExactlyElementsOf(snapshot.context().threads().stream()
                        .map(ReviewThread::id)
                        .toList());
    }

    @Test
    void outputThatIsNotJsonOrHasNoThreadsHasNoPositions() {
        assertThat(ThreadPositions.parse("not json")).isEmpty();
        assertThat(ThreadPositions.parse("[1, 2]")).isEmpty();
        assertThat(ThreadPositions.parse("{\"pr\": 1}")).isEmpty();
    }

    /** A sync job of {@code pr}, its refs stage pinning {@code head} and its recording stage holding {@code json}. */
    public static void sync(JdbcClient jdbc, String job, PrNumber pr, CommitSha head, String json) {
        jdbc.sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at)
                        VALUES (?, 'SYNC', ?, NULL, '{}', 'h', 'SUCCEEDED', 1, '2026-12-11T10:00:00Z')
                        """).params(job, pr.value()).update();
        String refs = SyncParams.serialise(
                new SyncParams(pr, null, null, "master", List.of()).withPins(head, head, Optional.empty()));
        jdbc.sql("INSERT INTO stage_result (job_id, stage, status, payload_json) VALUES (?, 'refs', 'COMPLETED', ?)")
                .params(job, refs)
                .update();
        jdbc.sql(
                        "INSERT INTO stage_result (job_id, stage, status, payload_json) VALUES (?, 'recording', 'COMPLETED', ?)")
                .params(job, json)
                .update();
    }

    @Test
    void thePositionsOfAHeadAreReadFromTheNewestSyncThatPinnedIt() {
        JdbcClient jdbc = JdbcClient.create(db.dataSource());
        sync(jdbc, "01JF0000000000000000000JA1", PR, HEAD, "{\"review_threads\": [{}, {}]}");
        sync(jdbc, "01JF0000000000000000000JA2", PR, HEAD, JSON);
        sync(jdbc, "01JF0000000000000000000JA3", PR, HEAD_2, "{\"review_threads\": [{\"outdated\": true}]}");
        sync(jdbc, "01JF0000000000000000000JA4", PrNumber.of(102), HEAD, "{\"review_threads\": []}");
        ThreadPositions positions = new ThreadPositions(db.dataSource());

        Map<String, ThreadPosition> first = positions.of(PR, HEAD);
        assertThat(first).as("JA2, the newer sync of the head").hasSize(4);
        assertThat(first.get("thread-2"))
                .isEqualTo(new ThreadPosition(
                        "thread-2", true, Optional.of(CommitSha.of(ORIGINAL)), Optional.of(Side.BASE)));
        assertThat(positions.of(PR, HEAD_2)).containsOnlyKeys("thread-1");
        assertThat(positions.of(PrNumber.of(102), HEAD)).isEmpty();
        assertThat(positions.of(PR, CommitSha.of("9".repeat(40))))
                .as("no sync pinned it")
                .isEmpty();
    }

    @Test
    void aSyncThatStoppedBeforeRecordingOrPinnedNothingIsSkipped() {
        JdbcClient jdbc = JdbcClient.create(db.dataSource());
        sync(jdbc, "01JF0000000000000000000JA1", PR, HEAD, JSON);
        sync(jdbc, "01JF0000000000000000000JA2", PR, HEAD, "{\"review_threads\": []}");
        jdbc.sql("DELETE FROM stage_result WHERE job_id = '01JF0000000000000000000JA2' AND stage = 'recording'")
                .update();
        sync(jdbc, "01JF0000000000000000000JA3", PR, HEAD, "{\"review_threads\": []}");
        jdbc.sql("UPDATE stage_result SET payload_json = 'not json' WHERE job_id = '01JF0000000000000000000JA3' "
                        + "AND stage = 'refs'")
                .update();

        assertThat(new ThreadPositions(db.dataSource()).of(PR, HEAD)).hasSize(4);
    }
}
