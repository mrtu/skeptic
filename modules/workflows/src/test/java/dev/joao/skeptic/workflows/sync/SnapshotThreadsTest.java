package dev.joao.skeptic.workflows.sync;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.internal.snapshot.SqlitePrSnapshots;
import dev.joao.skeptic.workflows.internal.sync.SnapshotParser;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Sync keeps the commit and side GitHub has for each review thread (FIX-37), as {@code pr_context.sh --json} prints
 * them since 2026-12-11, bounded and validated, and reads output from older skill versions as having none.
 */
final class SnapshotThreadsTest {

    static final PrNumber PR = PrNumber.of(101);
    static final CommitSha HEAD = CommitSha.of("1".repeat(40));
    static final CommitSha BASE = CommitSha.of("4".repeat(40));
    static final Instant AT = Instant.parse("2026-12-11T10:00:00Z");
    static final RepoPath CALC = RepoPath.of("src/Calc.java");

    static PrSnapshot parse(String fixture) throws IOException {
        String json = Files.readString(SyncFixture.fixtures().resolve("workflows/sync/" + fixture));
        return SnapshotParser.parse(json, PR, "master", HEAD, BASE, BASE, AT);
    }

    static PrSnapshot parseThreads(String threadsJson) {
        String json = "{\"pr\": 101, \"base_ref\": \"master\", \"review_threads\": " + threadsJson + "}";
        return SnapshotParser.parse(json, PR, "master", HEAD, BASE, BASE, AT);
    }

    @Test
    void readsGitHubsSideCommitsOriginalLineAndOutdated() throws IOException {
        List<ReviewThread> threads =
                parse("pr-context-thread-positions.json").context().threads();

        ReviewThread carried = threads.get(0);
        assertThat(carried.line()).contains(14);
        assertThat(carried.side()).contains(Side.HEAD);
        assertThat(carried.commit()).contains(CommitSha.of("1".repeat(40)));
        assertThat(carried.originalCommit()).contains(CommitSha.of("2".repeat(40)));
        assertThat(carried.originalLine()).contains(12);
        assertThat(carried.outdated()).isFalse();

        ReviewThread outdated = threads.get(1);
        assertThat(outdated.outdated()).isTrue();
        assertThat(outdated.commit()).isEmpty();
        assertThat(outdated.originalCommit()).contains(CommitSha.of("3".repeat(40)));
        assertThat(outdated.originalLine()).contains(5);

        assertThat(threads.get(2).side()).contains(Side.BASE);
    }

    @Test
    void aMalformedSideOidOrLineReadsAsAbsent() throws IOException {
        List<ReviewThread> threads =
                parse("pr-context-thread-positions.json").context().threads();

        ReviewThread malformed = threads.get(3);
        assertThat(malformed.side()).isEmpty();
        assertThat(malformed.commit()).as("not only hex").isEmpty();
        assertThat(malformed.originalCommit()).as("upper case").isEmpty();
        assertThat(malformed.originalLine()).as("negative").isEmpty();
        assertThat(malformed.line()).contains(9);

        ReviewThread onThePr = threads.get(4);
        assertThat(onThePr.path()).isEmpty();
        assertThat(onThePr.line()).isEmpty();
        assertThat(onThePr.side()).isEmpty();
        assertThat(onThePr.commit()).isEmpty();
    }

    @Test
    void outputFromSkillsBefore20261211HasNoPositions() throws IOException {
        List<ReviewThread> threads =
                parse("pr-context-threads-older-skill.json").context().threads();

        assertThat(threads)
                .containsExactly(
                        new ReviewThread(
                                "thread-1",
                                Optional.of(CALC),
                                Optional.of(14),
                                false,
                                threads.get(0).comments()),
                        new ReviewThread(
                                "thread-2",
                                Optional.of(CALC),
                                Optional.of(5),
                                false,
                                threads.get(1).comments()));
    }

    @Test
    void theTextIsCutAndABadPathOrLineIsAbsent() {
        String tooLong = "x".repeat(SnapshotParser.SNIPPET_MAX_CODE_POINTS + 10);
        String json = "[{\"author\": \"" + "a".repeat(1_000) + "\", \"snippet\": \"" + tooLong
                + "\", \"path\": \"../etc/passwd\", \"line\": 20000000, \"outdated\": \"yes\", \"commit\": 7}]";

        ReviewThread thread = parseThreads(json).context().threads().getFirst();

        String body = thread.comments().getFirst().body();
        assertThat(body.codePointCount(0, body.length())).isEqualTo(SnapshotParser.SNIPPET_MAX_CODE_POINTS);
        assertThat(body).endsWith("Read the rest on GitHub.]");
        assertThat(thread.comments().getFirst().author()).hasSize(SnapshotParser.AUTHOR_MAX_CODE_POINTS);
        assertThat(thread.path()).isEmpty();
        assertThat(thread.line()).isEmpty();
        assertThat(thread.outdated()).isFalse();
        assertThat(thread.commit()).isEmpty();
    }

    @Test
    void theStoredSnapshotKeepsThemAndAnOlderRowHasNone() throws IOException {
        try (TestDatabase db = TestDatabase.create(WorkflowsModule.SCHEMA)) {
            SqlitePrSnapshots store = new SqlitePrSnapshots(db.dataSource());
            PrSnapshot snapshot = parse("pr-context-thread-positions.json");
            store.save(snapshot);

            assertThat(store.latest(PR).orElseThrow().context().threads())
                    .containsExactlyElementsOf(snapshot.context().threads());

            JdbcClient jdbc = JdbcClient.create(db.dataSource());
            String older = """
                    {"pr":101,"title":"t","author":"a","body":"","state":"OPEN","baseRef":"master",
                     "mergeBase":"%s","stackParents":[],"linearIds":[],"ciChecks":[],
                     "threads":[{"id":"thread-1","path":"src/Calc.java","line":3,"resolved":false,
                       "comments":[{"author":"r","body":"b","createdAt":"2026-12-10T10:00:00Z"}]}]}
                    """.formatted(BASE.hex());
            jdbc.sql("UPDATE pr_head SET context_json = ?").param(older).update();

            ReviewThread stored =
                    store.latest(PR).orElseThrow().context().threads().getFirst();
            assertThat(stored.line()).contains(3);
            assertThat(stored.side()).isEmpty();
            assertThat(stored.commit()).isEmpty();
            assertThat(stored.originalCommit()).isEmpty();
            assertThat(stored.originalLine()).isEmpty();
            assertThat(stored.outdated()).isFalse();
        }
    }
}
