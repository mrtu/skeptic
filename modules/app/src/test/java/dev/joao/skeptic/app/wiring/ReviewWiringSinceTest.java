package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.review.ReplaySource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The real wiring hands the review handler and {@code GET /api/prs/{n}/since} the same "since the last review" reader
 * (UX-2), over the main clone of {@code make-repo.sh}: the endpoint lists the commit since the review file's head from
 * {@code git log}, and a REVIEW job run through fake-claude gets it and the user's context in its addendum, with the
 * prompt unchanged.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(ReviewWiringSinceTest.Replays.class)
class ReviewWiringSinceTest {

    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    private static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROOT = tempDir();
    private static final Path REPO_ROOT = repoRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        Path mainClone = ROOT.resolve("main");
        ProcessResult made = ProcessRunners.jdk()
                .run(ProcessSpec.of(
                                "bash",
                                REPO_ROOT.resolve("fixtures/git/make-repo.sh").toString(),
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
                () -> REPO_ROOT.resolve("fixtures/workflows/skill").toString());
        registry.add(
                "skeptic.review.claude-path",
                () -> REPO_ROOT.resolve("fixtures/workflows/claude").toString());
        registry.add(
                "skeptic.review.reviews-dir", () -> ROOT.resolve("pr-analysis").toString());
        registry.add("skeptic.review.preflight-ledger", ledger::toString);
        registry.add(
                "skeptic.review.expected-mcp-tools",
                () -> "mcp__skeptic__plan,mcp__skeptic__source,mcp__skeptic__submit_finding");
        registry.add(
                "skeptic.review.user-claude-md",
                () -> ROOT.resolve("no-claude-md").toString());
        registry.add(
                "skeptic.review.extra-environment.FAKE_CLAUDE_SCENARIO",
                () -> REPO_ROOT
                        .resolve("fixtures/fake-claude/scenarios/success")
                        .toString());
        registry.add(
                "skeptic.review.extra-environment.FAKE_CLAUDE_CALLS",
                () -> ROOT.resolve("claude-calls.jsonl").toString());
    }

    /** The recording a sync would have left. Sync can't run here: there is no {@code gh}. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Replays {
        @Bean
        @Primary
        ReplaySource sinceTestReplaySource() {
            return (pr, head) -> Optional.of(ROOT.resolve("replay"));
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JobQueue queue;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    FactsStore facts;

    @Autowired
    RebaseVerdicts verdicts;

    @Autowired
    Clock clock;

    @Test
    void theEndpointAndAReReviewSeeWhatChangedSinceTheReviewFile() throws Exception {
        CommitSha previous = CommitSha.of(git("rev-parse", HEAD.hex() + "~1"));
        String success = Files.readString(REPO_ROOT.resolve("fixtures/fake-claude/scenarios/success/review.md"));
        Files.createDirectories(ROOT.resolve("pr-analysis"));
        Files.writeString(
                ROOT.resolve("pr-analysis/NO-ISSUE_pr_101_review.md"), success.replace(HEAD.hex(), previous.hex()));
        snapshots.save(new PrSnapshot(
                PR,
                "Add build script",
                "test-author",
                "https://github.com/example/repo/pull/101",
                "master",
                HEAD,
                MERGE_BASE,
                MERGE_BASE,
                clock.instant(),
                new PrContext(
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
                        List.of())));
        facts.save(new FactsPack(PR, HEAD, MERGE_BASE, clock.instant(), List.of()));
        verdicts.record(new RebaseRecord(PR, previous, HEAD, RebaseResult.SUBSTANTIVE, clock.instant()));

        // The endpoint, over the main clone's git log
        JsonNode since =
                new Api(mvc).get("/api/prs/{n}/since", "/api/prs/101/since").json();
        assertThat(since.get("from").asString()).isEqualTo(previous.hex());
        assertThat(since.get("to").asString()).isEqualTo(HEAD.hex());
        assertThat(since.get("commits")).hasSize(1);
        assertThat(since.get("commits").get(0).get("subject").asString()).isEqualTo("Add executable build script");
        assertThat(since.get("files").get(0).get("path").asString()).isEqualTo("scripts/build.sh");
        assertThat(since.get("rebase").get("result").asString()).isEqualTo("SUBSTANTIVE");

        // A re-review with the user's context
        String params = JSON.writeValueAsString(Map.of("context", "Is the build script safe?"));
        Job job = queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(PR.value()), HEAD.hex(), params, JobPriority.USER));
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (!queue.findById(job.id()).orElseThrow().status().isTerminal()) {
            assertThat(System.nanoTime()).as("the review to finish").isLessThan(deadline);
            Thread.sleep(50);
        }
        String addendum =
                Files.readString(ROOT.resolve("runs").resolve(job.id().value()).resolve("control/addendum.md"));
        assertThat(addendum)
                .contains("## Since the last review\n")
                .contains("- Previous review: head `" + previous.hex() + "`, base `" + MERGE_BASE.hex() + "`")
                .contains(HEAD.hex() + " Test Author | Add executable build script")
                .contains("ADDED +3 -0 scripts/build.sh")
                .contains("## Context from the user for this review\n")
                .contains("```text\nIs the build script safe?\n```");
        List<String> argv = calls().getFirst();
        assertThat(argv.get(argv.indexOf("-p") + 1)).isEqualTo("/code-review 101");
    }

    private static List<List<String>> calls() throws IOException {
        return Files.readAllLines(ROOT.resolve("claude-calls.jsonl")).stream()
                .map(line -> {
                    List<String> argv = new java.util.ArrayList<>();
                    JSON.readTree(line).forEach(n -> argv.add(n.asString()));
                    return argv;
                })
                .toList();
    }

    private static String git(String... args) {
        List<String> command = new java.util.ArrayList<>(
                List.of("git", "-C", ROOT.resolve("main").toString()));
        command.addAll(List.of(args));
        ProcessResult result = ProcessRunners.jdk()
                .run(ProcessSpec.of(command).timeout(Duration.ofSeconds(30)).build());
        assertThat(result.succeeded()).as(result.stderrText()).isTrue();
        return result.stdoutText().strip();
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-review-since").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("settings.gradle.kts"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }
}
