package dev.joao.skeptic.workflows.sync;

import static dev.joao.skeptic.workflows.sync.SyncFixture.shellQuote;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.replay.ReplayRecord;
import dev.joao.skeptic.ai.replay.ReplayRecords;
import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import dev.joao.skeptic.workflows.internal.sync.SyncParams.PreviousReview;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What sync records: {@code rebase_check.sh} as the agent runs it (W2), CLIs it must refuse (W3, W6). */
final class SyncRecordingTest {

    private static final JobId JOB = JobId.of("01JDSYNC0000000000000000W2");

    @TempDir
    Path tempDir;

    @Test
    void aReReviewRecordsRebaseCheckWithTheAgentsArgumentsFromTheReviewFile() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        CommitSha oldBase = fixture.sha("pr101.merge_base");
        CommitSha oldHead = fixture.sha("pr101.head");
        fixture.movePrHead(101, fixture.sha("pr101.rereview"));
        Path reviews = tempDir.resolve("pr-analysis");
        SyncFixture.write(reviews.resolve("NO-ISSUE_pr_101_review.md"), reviewFile(oldHead, oldBase));
        Path calls = tempDir.resolve("rebase-calls");
        fixture.script("rebase_check.sh", """
                #!/bin/sh
                printf '%%s\\n' "$*" >> %s
                git rev-parse -q --verify "$5^{commit}" >/dev/null || exit 2
                echo REBASE_ONLY
                """.formatted(shellQuote(calls.toString())));
        fixture.script("pr_context.sh", jsonScript(101, "master"));
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        TestJobContext context = new TestJobContext();

        handler(fixture, Optional.empty(), Optional.of(reviews), snapshots).handle(JOB, params(), context);

        // SKILL.md: rebase_check.sh <PR> --old-base <Base SHA row> --old-head <Reviewed at head row>, nothing else
        assertThat(Files.readAllLines(calls))
                .containsExactly("101 --old-base " + oldBase.hex() + " --old-head " + oldHead.hex());
        assertThat(snapshots.latest(SyncFixture.pr(101)).orElseThrow().head()).isEqualTo(fixture.sha("pr101.rereview"));
        assertThat(SyncParams.parse(context.resumeData("refs").orElseThrow()).previousReview())
                .contains(new PreviousReview(oldBase, oldHead));
        // The previous head was fetched into the main clone, on its own
        assertThat(fixture.exec(fixture.main, "git", "rev-parse", "refs/heads/previous-101")
                        .strip())
                .isEqualTo(oldHead.hex());
    }

    @Test
    void aPreviousHeadGitHubNoLongerServesIsRecordedAsUnreachableAndTheSyncGoesOn() throws Exception {
        // F2-1: the review file names a commit origin does not have (force-pushed away, or a wrong SHA)
        SyncFixture fixture = SyncFixture.create(tempDir);
        CommitSha oldBase = fixture.sha("pr101.merge_base");
        CommitSha gone = CommitSha.of("0123456789abcdef0123456789abcdef01234567");
        Path reviews = tempDir.resolve("pr-analysis");
        SyncFixture.write(reviews.resolve("NO-ISSUE_pr_101_review.md"), reviewFile(gone, oldBase));
        Path calls = tempDir.resolve("rebase-calls");
        // Like the real script: it asks gh for the base branch, then finds the old head unreachable
        fixture.script("rebase_check.sh", """
                #!/bin/sh
                printf '%%s\\n' "$*" >> %s
                gh pr view "$1" --json baseRefName -q .baseRefName > /dev/null || exit 3
                git rev-parse -q --verify "$5^{commit}" >/dev/null || { echo "old head unreachable" >&2; exit 2; }
                echo REBASE_ONLY
                """.formatted(shellQuote(calls.toString())));
        fixture.script("pr_context.sh", jsonScript(101, "master"));
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        TestJobContext context = new TestJobContext();
        SyncHandler handler = handler(fixture, Optional.empty(), Optional.of(reviews), snapshots);

        handler.handle(JOB, params(), context);

        assertThat(context.stages()).containsKeys(handler.stages().toArray(String[]::new));
        assertThat(Files.readAllLines(calls))
                .containsExactly("101 --old-base " + oldBase.hex() + " --old-head " + gone.hex());
        assertThat(snapshots.latest(SyncFixture.pr(101))).isPresent();
        // The script's gh call is recorded, so the agent's own run replays with no miss
        List<ReplayRecord> records = ReplayRecords.read(fixture.runDir(JOB).resolve("control/replay/gh.jsonl"));
        assertThat(records)
                .extracting(ReplayRecord::argv)
                .contains(List.of("pr", "view", "101", "--json", "baseRefName", "-q", ".baseRefName"));
    }

    @Test
    void aRebaseCheckThatFailsOtherwiseStillFailsTheSync() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        Path reviews = tempDir.resolve("pr-analysis");
        SyncFixture.write(
                reviews.resolve("NO-ISSUE_pr_101_review.md"),
                reviewFile(fixture.sha("pr101.head"), fixture.sha("pr101.merge_base")));
        fixture.script("rebase_check.sh", "#!/bin/sh\necho 'Could not read the base branch' >&2\nexit 3\n");
        fixture.script("pr_context.sh", jsonScript(101, "master"));
        SyncHandler handler = handler(fixture, Optional.empty(), Optional.of(reviews), new InMemoryPrSnapshots());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> handler.handle(JOB, params(), new TestJobContext()))
                .isInstanceOf(dev.joao.skeptic.core.InfrastructureException.class)
                .hasMessageContaining("exit 3")
                .hasMessageContaining("Could not read the base branch");
    }

    @Test
    void jobParamsNameThePreviousReviewWhenThereIsNoReviewsDirectory() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        CommitSha oldBase = fixture.sha("pr101.merge_base");
        CommitSha oldHead = fixture.sha("pr101.head");
        Path calls = tempDir.resolve("rebase-calls");
        fixture.script("rebase_check.sh", "#!/bin/sh\nprintf '%s\\n' \"$*\" >> " + shellQuote(calls.toString()) + "\n");
        fixture.script("pr_context.sh", jsonScript(101, "master"));
        String params = SyncParams.serialise(new SyncParams(
                SyncFixture.pr(101),
                null,
                null,
                "master",
                List.of(),
                Optional.of(new PreviousReview(oldBase, oldHead))));

        // The same head as the previous review: the agent still runs rebase_check.sh (IDENTICAL)
        handler(fixture, Optional.empty(), Optional.empty(), new InMemoryPrSnapshots())
                .handle(JOB, params, new TestJobContext());

        assertThat(Files.readAllLines(calls))
                .containsExactly("101 --old-base " + oldBase.hex() + " --old-head " + oldHead.hex());
    }

    @Test
    void anInitialReviewRecordsNoRebaseCheck() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        Path calls = tempDir.resolve("rebase-calls");
        fixture.script("rebase_check.sh", "#!/bin/sh\necho called >> " + shellQuote(calls.toString()) + "\n");
        fixture.script("pr_context.sh", jsonScript(101, "master"));

        handler(fixture, Optional.empty(), Optional.of(tempDir.resolve("empty-reviews")), new InMemoryPrSnapshots())
                .handle(JOB, params(), new TestJobContext());

        assertThat(calls).doesNotExist();
    }

    @Test
    void aWriteThroughTheGeneratedGhWrapperIsRefusedAndRecordedAsRefused() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        Path outcome = tempDir.resolve("merge-outcome");
        fixture.script("pr_context.sh", """
                #!/bin/sh
                gh pr view 101 --json number > /dev/null
                gh pr merge 101 --squash 2> %1$s.err
                echo "exit $?" >> %1$s
                cat <<'EOF'
                %2$s
                EOF
                """.formatted(
                        shellQuote(outcome.toString()), SyncFixture.snapshotJson(101, "master")));

        handler(fixture, Optional.empty(), Optional.empty(), new InMemoryPrSnapshots())
                .handle(JOB, params(), new TestJobContext());

        assertThat(Files.readAllLines(outcome)).containsExactly("exit 1", "exit 1");
        assertThat(Files.readString(Path.of(outcome + ".err")))
                .startsWith("skeptic: recorder refused a non-read call: gh pr merge 101 --squash");
        // The real gh saw the reads, never the merge
        assertThat(Files.readAllLines(fixture.ghLog)).isNotEmpty().noneMatch(line -> line.contains("merge"));
        List<ReplayRecord> records = ReplayRecords.read(fixture.runDir(JOB).resolve("control/replay/gh.jsonl"));
        assertThat(records)
                .filteredOn(ReplayRecord::isRefused)
                .extracting(ReplayRecord::argv)
                .containsOnly(List.of("pr", "merge", "101", "--squash"));
        assertThat(records).filteredOn(r -> !r.isRefused()).isNotEmpty();
    }

    @Test
    void anUnconfiguredLinearIsRefusedInsteadOfFoundFurtherDownPath() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        Path seen = tempDir.resolve("linear-seen");
        // Like pr_context.sh --linear: command -v linear, then linear issue view
        fixture.script(
                "pr_context.sh", """
                #!/bin/sh
                command -v linear >> %1$s
                linear issue view ENG-1 --format=json 2>> %1$s
                echo "exit $?" >> %1$s
                echo "PATH=$PATH" >> %1$s
                cat <<'EOF'
                %2$s
                EOF
                """.formatted(shellQuote(seen.toString()), SyncFixture.snapshotJson(101, "master")));

        handler(fixture, Optional.empty(), Optional.empty(), new InMemoryPrSnapshots())
                .handle(JOB, params(), new TestJobContext());

        Path bin = fixture.runDir(JOB).resolve("sync/bin");
        List<String> lines = Files.readAllLines(seen);
        assertThat(lines.get(0)).isEqualTo(bin.resolve("linear").toString());
        assertThat(lines.get(1))
                .isEqualTo("skeptic: not configured for sync, refused: linear issue view ENG-1 --format=json");
        assertThat(lines.get(2)).isEqualTo("exit 1");
        assertThat(lines.get(3))
                .isEqualTo("PATH=" + bin + ":/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin");
    }

    private SyncHandler handler(
            SyncFixture fixture, Optional<Path> linear, Optional<Path> reviews, InMemoryPrSnapshots snapshots) {
        return fixture.handler(
                fixture.settings(fixture.fakeGh(), linear, reviews),
                snapshots,
                new FactsBuilder(List.of(), new MutableClock()),
                new InMemoryFactsStore());
    }

    static String jsonScript(int pr, String baseRef) {
        return "#!/bin/sh\ncat <<'EOF'\n" + SyncFixture.snapshotJson(pr, baseRef) + "EOF\n";
    }

    static String reviewFile(CommitSha head, CommitSha base) {
        return """
                # PR #101 Review - Add subtract method and User model

                | Review metadata | |
                |---|---|
                | PR | [#101](https://github.com/netspringio/netspring/pull/101) |
                | Author | test-author |
                | Reviewed at head | `%s` |
                | Base branch | `master` |
                | Base SHA | `%s` |
                | Verdict | Approve |

                ## Summary

                Synthetic review.

                ## Review log

                ### 2026-01-10 - initial review @ `%s` (skill 2026-09-09) - Approve
                """.formatted(head.hex(), base.hex(), head.shortHex());
    }

    private static String params() {
        return SyncParams.serialise(new SyncParams(SyncFixture.pr(101), null, null, "master", List.of()));
    }
}
