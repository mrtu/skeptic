package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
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
 * UX-1: the wired sync stores the verdict of the {@code rebase_check.sh} it records in the app's
 * {@link RebaseVerdicts}, where the PR status API and the carry forward read it. The real wiring and processes over a
 * fixture origin, as {@link ReReviewRecordingTest} drives them.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WorkflowsWiringVerdictTest {

    private static final GitHubFixture GITHUB = GitHubFixture.create("skeptic-verdict");
    private static final CommitSha OLD_BASE = GITHUB.sha("pr101.merge_base");
    private static final CommitSha OLD_HEAD = GITHUB.sha("pr101.head");
    private static final CommitSha NEW_HEAD = GITHUB.sha("pr101.rereview");
    private static final Path REVIEWS = GITHUB.root.resolve("pr-analysis");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        GITHUB.pushPr(101, NEW_HEAD);
        GitHubFixture.write(
                REVIEWS.resolve("NO-ISSUE_pr_101_review.md"), ReReviewRecordingTest.reviewFile(OLD_HEAD, OLD_BASE));
        GITHUB.prContext();
        GITHUB.snapshot(101, "[]", "[]");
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

    @Autowired
    RebaseVerdicts verdicts;

    @Test
    void aReReviewsSyncStoresTheRebaseVerdictForThePinnedHead() {
        Api.Response created = new Api(mvc).post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":101}");
        assertThat(created.status()).as(created.json().toString()).isEqualTo(202);
        JobId id = JobId.of(created.json().get("id").asString());
        GitHubFixture.await(
                "the sync to finish",
                () -> queue.findById(id).orElseThrow().status().isTerminal());
        Job job = queue.findById(id).orElseThrow();
        assertThat(job.status()).as("%s", job.error()).isEqualTo(JobStatus.SUCCEEDED);

        assertThat(verdicts.forHead(PrNumber.of(101), NEW_HEAD))
                .hasValueSatisfying(v -> {
                    assertThat(v.from()).isEqualTo(OLD_HEAD);
                    assertThat(v.to()).isEqualTo(NEW_HEAD);
                    assertThat(v.result()).isEqualTo(RebaseResult.REBASE_ONLY);
                })
                .map(RebaseRecord::pr)
                .contains(PrNumber.of(101));
    }
}
