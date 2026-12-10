package dev.joao.skeptic.workflows.sync;

import static dev.joao.skeptic.workflows.sync.SyncFixture.shellQuote;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.InMemoryRebaseVerdicts;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import dev.joao.skeptic.workflows.rebase.SqliteRebaseVerdicts;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Sync stores the verdict of the {@code rebase_check.sh} it records (UX §3.1): every exit code, for the pinned head
 * against the previous review's head, none on a first review, one after a resumed recording.
 */
final class SyncRebaseVerdictTest {

    private static final JobId JOB = JobId.of("01JDSYNC0000000000000000R1");
    private static final Instant NOW = Instant.parse("2026-12-10T09:00:00Z");

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @CsvSource({"0, REBASE_ONLY", "1, SUBSTANTIVE", "2, UNREACHABLE"})
    void everyExitCodeIsStoredForThePinnedHeadAgainstTheReviewedHead(int exit, RebaseResult expected) throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        CommitSha reviewed = fixture.sha("pr101.head");
        CommitSha pinned = fixture.sha("pr101.rebased");
        fixture.movePrHead(101, pinned);
        Path reviews = reviewsWith(fixture, reviewed);
        fixture.script("rebase_check.sh", "#!/bin/sh\nexit " + exit + "\n");
        fixture.script("pr_context.sh", SyncRecordingTest.jsonScript(101, "master"));
        InMemoryRebaseVerdicts verdicts = new InMemoryRebaseVerdicts();

        handler(fixture, reviews, verdicts, new MutableClock(NOW)).handle(JOB, params(), new TestJobContext());

        assertThat(verdicts.all())
                .containsExactly(new RebaseRecord(
                        SyncFixture.pr(101),
                        reviewed,
                        pinned,
                        expected,
                        NOW,
                        Optional.of(fixture.sha("pr101.merge_base"))));
    }

    @Test
    void aFirstReviewStoresNoVerdict() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        fixture.script("rebase_check.sh", "#!/bin/sh\nexit 0\n");
        fixture.script("pr_context.sh", SyncRecordingTest.jsonScript(101, "master"));
        InMemoryRebaseVerdicts verdicts = new InMemoryRebaseVerdicts();

        handler(fixture, tempDir.resolve("no-reviews"), verdicts, new MutableClock(NOW))
                .handle(JOB, params(), new TestJobContext());

        assertThat(verdicts.all()).isEmpty();
    }

    @Test
    void aRebaseCheckThatFailsStoresNoVerdict() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        Path reviews = reviewsWith(fixture, fixture.sha("pr101.head"));
        fixture.script("rebase_check.sh", "#!/bin/sh\nexit 3\n");
        fixture.script("pr_context.sh", SyncRecordingTest.jsonScript(101, "master"));
        InMemoryRebaseVerdicts verdicts = new InMemoryRebaseVerdicts();
        SyncHandler handler = handler(fixture, reviews, verdicts, new MutableClock(NOW));

        assertThatThrownBy(() -> handler.handle(JOB, params(), new TestJobContext()))
                .hasMessageContaining("exit 3");
        assertThat(verdicts.all()).isEmpty();
    }

    @Test
    void aResumedRecordingLeavesOneVerdictTheNewest() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        CommitSha reviewed = fixture.sha("pr101.head");
        CommitSha pinned = fixture.sha("pr101.rebased");
        fixture.movePrHead(101, pinned);
        Path reviews = reviewsWith(fixture, reviewed);
        fixture.script("rebase_check.sh", "#!/bin/sh\nexit 0\n");
        // The JSON snapshot fails once, after rebase_check.sh ran: the recording stage runs again on the resume
        Path failedOnce = tempDir.resolve("failed-once");
        fixture.script("pr_context.sh", """
                #!/bin/sh
                if [ "$3" = "--json" ] && [ ! -e %s ]; then : > %s; echo boom >&2; exit 1; fi
                cat <<'EOF'
                %s
                EOF
                """.formatted(
                        shellQuote(failedOnce.toString()),
                        shellQuote(failedOnce.toString()),
                        SyncFixture.snapshotJson(101, "master")));
        try (TestDatabase db = TestDatabase.create(WorkflowsModule.SCHEMA)) {
            SqliteRebaseVerdicts verdicts = new SqliteRebaseVerdicts(db.dataSource());
            MutableClock clock = new MutableClock(NOW);
            SyncHandler handler = handler(fixture, reviews, verdicts, clock);
            TestJobContext context = new TestJobContext();

            assertThatThrownBy(() -> handler.handle(JOB, params(), context)).hasMessageContaining("boom");
            assertThat(context.isStageComplete("recording")).isFalse();
            clock.advance(Duration.ofMinutes(5));
            handler.handle(JOB, params(), context);

            assertThat(db.jdbc()
                            .sql("SELECT COUNT(*) FROM rebase_verdict")
                            .query(Integer.class)
                            .single())
                    .isEqualTo(1);
            assertThat(verdicts.forHead(SyncFixture.pr(101), pinned))
                    .contains(new RebaseRecord(
                            SyncFixture.pr(101),
                            reviewed,
                            pinned,
                            RebaseResult.REBASE_ONLY,
                            NOW.plus(Duration.ofMinutes(5)),
                            Optional.of(fixture.sha("pr101.merge_base"))));
        }
    }

    private Path reviewsWith(SyncFixture fixture, CommitSha reviewed) {
        Path reviews = tempDir.resolve("pr-analysis");
        SyncFixture.write(
                reviews.resolve("NO-ISSUE_pr_101_review.md"),
                SyncRecordingTest.reviewFile(reviewed, fixture.sha("pr101.merge_base")));
        return reviews;
    }

    private static SyncHandler handler(
            SyncFixture fixture,
            Path reviews,
            dev.joao.skeptic.core.review.RebaseVerdicts verdicts,
            MutableClock clock) {
        return fixture.handler(
                fixture.settings(fixture.fakeGh(), Optional.empty(), Optional.of(reviews)),
                new InMemoryPrSnapshots(),
                new FactsBuilder(List.of(), new MutableClock()),
                new InMemoryFactsStore(),
                verdicts,
                clock);
    }

    private static String params() {
        return SyncParams.serialise(new SyncParams(SyncFixture.pr(101), null, null, "master", List.of()));
    }
}
