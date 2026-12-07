package dev.joao.skeptic.app.cli;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.app.api.jobs.GateHandler;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.cli.Shell.Result;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.review.ReplaySource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * FIX-6 C2: {@code bin/skeptic review --wait} against the real app with the real review handler and fake-claude,
 * the session token from {@code POST /api/session}. A review that needs attention exits 2, the code DESIGN §5.4
 * gives it, and prints the reason the queue recorded. {@link GateHandler} stands in for sync, which needs
 * {@code gh}.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = GateHandlerConfig.NO_GH)
@ActiveProfiles("test")
@Import({GateHandlerConfig.class, CliReviewAgainstAppTest.Replays.class})
class CliReviewAgainstAppTest {

    private static final PrNumber PR = PrNumber.of(101);
    /** {@code pr101.rereview} of the fixture repo: a real commit that the fake review file doesn't name. */
    private static final CommitSha REREVIEW = CommitSha.of("ce96b7f03c29b216d773e6622df1b399e736d7c8");

    private static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    private static final Path ROOT = Shell.tempDir("skeptic-cli-review");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        Path mainClone = ROOT.resolve("main");
        var made = ProcessRunners.jdk()
                .run(ProcessSpec.of(
                                "bash",
                                Shell.REPO.resolve("fixtures/git/make-repo.sh").toString(),
                                mainClone.toString())
                        .timeout(Duration.ofMinutes(2))
                        .build());
        assertThat(made.succeeded()).as(made.stderrText()).isTrue();
        Path ledger = ROOT.resolve("preflight.jsonl");
        PreflightLedger.file(ledger)
                .record(new PreflightResult(
                        "2.1.322",
                        CliIdentity.settingsTemplateHash(),
                        true,
                        List.of(new PreflightResult.Check("network", true, "blocked")),
                        RunStatus.SUCCEEDED,
                        0,
                        Instant.parse("2026-12-07T09:00:00Z")));
        Files.createDirectories(ROOT.resolve("replay"));
        Files.writeString(ROOT.resolve("replay/gh.jsonl"), "");

        registry.add("skeptic.git.main-clone", mainClone::toString);
        registry.add("skeptic.git.github-url", () -> "https://github.com/example/repo");
        registry.add("skeptic.run-root", () -> ROOT.resolve("runs").toString());
        registry.add(
                "skeptic.skill-dir",
                () -> Shell.REPO.resolve("fixtures/workflows/skill").toString());
        registry.add(
                "skeptic.review.claude-path",
                () -> Shell.REPO.resolve("fixtures/workflows/claude").toString());
        registry.add(
                "skeptic.review.reviews-dir", () -> ROOT.resolve("pr-analysis").toString());
        registry.add("skeptic.review.preflight-ledger", ledger::toString);
        registry.add(
                "skeptic.review.user-claude-md",
                () -> ROOT.resolve("no-claude-md").toString());
        registry.add(
                "skeptic.review.expected-mcp-tools",
                () -> "mcp__skeptic__plan,mcp__skeptic__source,mcp__skeptic__submit_finding");
        registry.add(
                "skeptic.review.extra-environment.FAKE_CLAUDE_SCENARIO",
                () -> Shell.REPO
                        .resolve("fixtures/fake-claude/scenarios/success")
                        .toString());
    }

    /** The recording a sync would have left. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Replays {
        @Bean
        @Primary
        ReplaySource cliReviewReplaySource() {
            return (pr, head) -> Optional.of(ROOT.resolve("replay"));
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    GateHandler gates;

    @Autowired
    JobQueue queue;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    FactsStore facts;

    @Autowired
    Clock clock;

    @AfterEach
    void openGates() throws InterruptedException {
        gates.openAll();
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!queue.list(JobFilter.all()).stream().allMatch(j -> j.status().isTerminal())) {
            assertThat(System.nanoTime()).as("the queue to be idle").isLessThan(deadline);
            Thread.sleep(50);
        }
        gates.closeNewGates();
    }

    @Test
    void aReviewThatNeedsAttentionExitsTwo() {
        // The PR is synced at a head the fake's review file doesn't name, so the head check stops the review
        synced(REREVIEW);
        gates.open(PR.value());

        Result result = new Shell(Shell.tempDir("skeptic-cli-review-home"))
                .port(port)
                .skeptic("review", Integer.toString(PR.value()), "--wait", "--effort", "low");

        assertThat(result.exit()).as("%s", result).isEqualTo(2);
        Job review = queue.list(JobFilter.forPr(PR.value())).stream()
                .filter(j -> j.type() == JobType.REVIEW)
                .findFirst()
                .orElseThrow();
        assertThat(review.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(review.effort()).contains("low");
        assertThat(result.out())
                .contains("  review  claude-started  ")
                .contains("review job " + review.id().value() + " NEEDS_ATTENTION: HEAD_MISMATCH: Reviewed at head");
        assertThat(result.out()).doesNotContain("Review file:");
    }

    private void synced(CommitSha head) {
        PrContext context = new PrContext(
                PR,
                "Add build script",
                "test-author",
                "",
                "open",
                "master",
                MERGE_BASE,
                List.of(),
                List.of(),
                List.of(),
                List.of());
        snapshots.save(new PrSnapshot(
                PR,
                "Add build script",
                "test-author",
                "https://github.com/example/repo/pull/101",
                "master",
                head,
                MERGE_BASE,
                MERGE_BASE,
                clock.instant(),
                context));
        facts.save(new FactsPack(PR, head, MERGE_BASE, clock.instant(), List.of()));
    }
}
