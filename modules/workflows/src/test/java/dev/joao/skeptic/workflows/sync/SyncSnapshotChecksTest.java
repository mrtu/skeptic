package dev.joao.skeptic.workflows.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The snapshot is pinned to the PR's real base branch (W4) and belongs to the job's PR (W5). */
final class SyncSnapshotChecksTest {

    private static final JobId JOB = JobId.of("01JDSYNC0000000000000000W4");

    @TempDir
    Path tempDir;

    @Test
    void theFactsPackHoldsTier1FactsFromTheSnapshotAndTheDiff() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        fixture.script("pr_context.sh", SyncRecordingTest.jsonScript(101, "master"));
        MutableClock clock = new MutableClock();
        GitModule git = new GitModule(fixture.runner);
        InMemoryFindings findings = new InMemoryFindings(
                git.objects(fixture.main), git.diffs(fixture.main), new UlidGenerator(clock, new Random(1)));
        InMemoryFactsStore facts = new InMemoryFactsStore();
        SyncHandler handler = fixture.handler(
                fixture.settings(fixture.fakeGh(), Optional.empty(), Optional.empty()),
                new InMemoryPrSnapshots(),
                FactsBuilder.tier1(findings, clock),
                facts);

        handler.handle(JOB, params(101, "master"), new TestJobContext());

        FactsPack pack =
                facts.at(SyncFixture.pr(101), fixture.sha("pr101.head")).orElseThrow();
        assertThat(pack.mergeBase()).isEqualTo(fixture.sha("pr101.merge_base"));
        // size and file classes from the diff, the failing check and the open thread from the snapshot
        assertThat(pack.facts())
                .extracting(Fact::kind)
                .contains(FactKind.SIZE, FactKind.FILE_CLASS, FactKind.CI_CHECK, FactKind.THREADS);
    }

    @Test
    void aStackedPrIsPinnedToItsOwnBaseBranchNotMaster() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        fixture.script("pr_context.sh", SyncRecordingTest.jsonScript(102, "pr101-branch"));
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        TestJobContext context = new TestJobContext();

        handler(fixture, snapshots).handle(JOB, params(102, "pr101-branch"), context);

        PrSnapshot snapshot = snapshots.latest(SyncFixture.pr(102)).orElseThrow();
        // PR 102 is based on pr101-branch, which moved on to the re-review head: the merge-base is PR 101 head
        assertThat(snapshot.baseTip()).isEqualTo(fixture.sha("pr101.rereview"));
        assertThat(snapshot.mergeBase()).isEqualTo(fixture.sha("pr101.head"));
        assertThat(snapshot.head()).isEqualTo(fixture.sha("pr102.head"));
        assertThat(context.resumeData("diff")).contains("1 files, +10 -0");
        Path repo = fixture.runDir(JOB).resolve("repo");
        assertThat(fixture.exec(repo, "git", "rev-parse", "refs/remotes/origin/pr101-branch")
                        .strip())
                .isEqualTo(fixture.sha("pr101.rereview").hex());
    }

    @Test
    void aBaseBranchOtherThanThePinnedOneFailsAndSavesNothing() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        fixture.script("pr_context.sh", SyncRecordingTest.jsonScript(102, "pr101-branch"));
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        TestJobContext context = new TestJobContext();

        assertThatThrownBy(() -> handler(fixture, snapshots).handle(JOB, params(102, "master"), context))
                .hasMessageContaining("based on 'pr101-branch'")
                .hasMessageContaining("pinned 'master'");

        assertThat(snapshots.latest(SyncFixture.pr(102))).isEmpty();
        assertThat(context.stages()).doesNotContainKey("snapshot");
    }

    @Test
    void aSnapshotOfAnotherPrFailsAndSavesNothing() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        fixture.script("pr_context.sh", SyncRecordingTest.jsonScript(999, "master"));
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        TestJobContext context = new TestJobContext();

        assertThatThrownBy(() -> handler(fixture, snapshots).handle(JOB, params(101, "master"), context))
                .hasMessageContaining("described PR 999, but the job syncs PR 101");

        assertThat(snapshots.latest(SyncFixture.pr(101))).isEmpty();
        assertThat(snapshots.latest(SyncFixture.pr(999))).isEmpty();
        assertThat(context.stages()).doesNotContainKey("snapshot");
    }

    private static SyncHandler handler(SyncFixture fixture, InMemoryPrSnapshots snapshots) {
        return fixture.handler(
                fixture.settings(fixture.fakeGh(), Optional.empty(), Optional.empty()),
                snapshots,
                new FactsBuilder(List.of(), new MutableClock()),
                new InMemoryFactsStore());
    }

    private static String params(int pr, String baseRef) {
        return SyncParams.serialise(new SyncParams(SyncFixture.pr(pr), null, null, baseRef, List.of()));
    }
}
