package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobQueue;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * X1: a re-review from the installed app records the agent's {@code rebase_check.sh}, so it replays with no misses.
 * The real wiring and processes: a SYNC enqueued over HTTP fetches from a fixture origin, runs the fake skill's
 * scripts through the app's recorders and a fake real {@code gh}, and then the agent's call, as {@code SKILL.md} gives
 * it, runs through AI-1's replay shim alone.
 *
 * <p>Before X1 the wiring gave sync no reviews directory and the API refused {@code oldBase} and {@code oldHead}: the
 * script's {@code gh pr view N --json baseRefName} missed and it died with "Could not read the base branch".
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReReviewRecordingTest {

    private static final GitHubFixture GITHUB = GitHubFixture.create("skeptic-rereview");
    private static final CommitSha OLD_BASE = GITHUB.sha("pr101.merge_base");
    private static final CommitSha OLD_HEAD = GITHUB.sha("pr101.head");
    private static final Path REVIEWS = GITHUB.root.resolve("pr-analysis");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        // PR 101 was reviewed at its head and has been pushed to since. PR 103 has no review file
        GITHUB.pushPr(101, GITHUB.sha("pr101.rereview"));
        GITHUB.pushPr(103, GITHUB.sha("pr101.rereview"));
        GitHubFixture.write(REVIEWS.resolve("NO-ISSUE_pr_101_review.md"), reviewFile(OLD_HEAD, OLD_BASE));
        GITHUB.prContext();
        GITHUB.snapshot(101, "[]", "[]");
        GITHUB.snapshot(103, "[]", "[]");
        GITHUB.rebaseCheck();

        registry.add("skeptic.git.main-clone", GITHUB.main::toString);
        registry.add("skeptic.sync.gh-path", GITHUB.gh::toString);
        registry.add(
                "skeptic.sync.linear-path",
                () -> GITHUB.root.resolve("no-linear").toString());
        registry.add("skeptic.skill-dir", GITHUB.skillDir::toString);
        registry.add("skeptic.run-root", () -> GITHUB.root.resolve("runs").toString());
        registry.add("skeptic.review.reviews-dir", REVIEWS::toString);
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JobQueue queue;

    @Test
    void aReReviewFindsThePreviousReviewInTheReviewsDirectoryAndReplaysRebaseCheck() {
        Path runDir = sync("{\"type\":\"SYNC\",\"pr\":101}");

        // SKILL.md: rebase_check.sh <PR> --old-base <Base SHA row> --old-head <Reviewed at head row>
        ProcessResult replayed = GitHubFixture.replay(
                runDir,
                GITHUB.skillDir.resolve("scripts/rebase_check.sh"),
                "101",
                "--old-base",
                OLD_BASE.hex(),
                "--old-head",
                OLD_HEAD.hex());

        assertThat(replayed.exitCode()).as(replayed.stderrText()).isZero();
        assertThat(replayed.stdoutText()).isEqualTo("REBASE_ONLY master\n");
        assertThat(GitHubFixture.misses(runDir)).doesNotExist();
    }

    @Test
    void oldBaseAndOldHeadParamsNameThePreviousReviewWhenNoReviewFileExists() {
        Path runDir = sync("{\"type\":\"SYNC\",\"pr\":103,\"params\":{\"oldBase\":\"" + OLD_BASE.hex()
                + "\",\"oldHead\":\"" + OLD_HEAD.hex() + "\"}}");

        ProcessResult replayed = GitHubFixture.replay(
                runDir,
                GITHUB.skillDir.resolve("scripts/rebase_check.sh"),
                "103",
                "--old-base",
                OLD_BASE.hex(),
                "--old-head",
                OLD_HEAD.hex());

        assertThat(replayed.exitCode()).as(replayed.stderrText()).isZero();
        assertThat(GitHubFixture.misses(runDir)).doesNotExist();
    }

    /** Enqueues a sync over HTTP, waits for it to succeed and returns its run directory. */
    private Path sync(String body) {
        Api.Response created = new Api(mvc).post("/api/jobs", "/api/jobs", body);
        assertThat(created.status()).as(created.json().toString()).isEqualTo(202);
        JobId id = JobId.of(created.json().get("id").asString());
        GitHubFixture.await(
                "the sync to finish",
                () -> queue.findById(id).orElseThrow().status().isTerminal());
        Job job = queue.findById(id).orElseThrow();
        assertThat(job.status()).as("%s", job.error()).isEqualTo(JobStatus.SUCCEEDED);
        return GITHUB.root.resolve("runs").resolve(id.value());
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
}
