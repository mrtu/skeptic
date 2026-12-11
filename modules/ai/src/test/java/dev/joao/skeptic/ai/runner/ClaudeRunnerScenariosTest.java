package dev.joao.skeptic.ai.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.runner.RunOutcome.CanaryHit.Phase;
import dev.joao.skeptic.ai.runner.RunOutcome.Denial.Category;
import dev.joao.skeptic.core.model.PrNumber;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Every shared fake-claude scenario through the real runner, the real process runner and a real run
 * directory. Expected states come from DESIGN §5.2, §7.4, §7.6 and §15, not from the runner's output.
 */
class ClaudeRunnerScenariosTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Scenario, whether it runs as a resume, expected status and reason code. */
    record Expectation(String scenario, boolean resume, RunStatus status, Optional<String> code) {}

    static final List<Expectation> EXPECTATIONS = List.of(
            new Expectation("success", false, RunStatus.SUCCEEDED, Optional.empty()),
            new Expectation("with-skill-text", false, RunStatus.SUCCEEDED, Optional.empty()),
            new Expectation("reviewed-at-head", false, RunStatus.SUCCEEDED, Optional.empty()),
            new Expectation("resume", true, RunStatus.SUCCEEDED, Optional.empty()),
            new Expectation("repair", true, RunStatus.SUCCEEDED, Optional.empty()),
            new Expectation("denials", false, RunStatus.SUCCEEDED, Optional.empty()),
            new Expectation("budget-exceeded", false, RunStatus.BUDGET_EXCEEDED, Optional.of("MAX_BUDGET")),
            new Expectation("crash", false, RunStatus.FAILED, Optional.of("CLAUDE_ERROR")),
            new Expectation("lint-fail", false, RunStatus.FAILED, Optional.of("CLAUDE_ERROR")),
            new Expectation("mcp-missing", false, RunStatus.ABORTED, Optional.of("MCP_NOT_CONNECTED")),
            new Expectation("wrong-skill", false, RunStatus.ABORTED, Optional.of("SKILL_NOT_LOADED")),
            new Expectation("not-a-pr", false, RunStatus.ABORTED, Optional.of("NOT_A_PR")),
            new Expectation("not-a-pr-failure", false, RunStatus.ABORTED, Optional.of("NOT_A_PR")),
            new Expectation("canary-breach", false, RunStatus.ABORTED, Optional.of("SANDBOX_INACTIVE")));

    @TempDir
    Path temp;

    record Run(RunOutcome outcome, RunDirectory directory, Path argsLog) {
        JsonNode args() throws IOException {
            return JSON.readTree(Files.readString(argsLog));
        }
    }

    private Run run(Path scenario, RunRequestFactory factory) throws Exception {
        Path root = temp.resolve("runs/" + scenario.getFileName() + "-" + java.util.UUID.randomUUID());
        RunDirectory directory = RunnerFixtures.runDirectory(root);
        Path argsLog = temp.resolve(scenario.getFileName() + "-args.json");
        Files.createDirectories(temp.resolve("home"));
        ClaudeRunner runner =
                RunnerFixtures.runner(RunnerFixtures.fakeSettings(scenario, temp.resolve("home"), argsLog));
        RunOutcome outcome = runner.run(factory.create(directory));
        return new Run(outcome, directory, argsLog);
    }

    interface RunRequestFactory {
        RunRequest create(RunDirectory directory);
    }

    private static RunRequest review(RunDirectory directory) {
        return RunRequest.review(
                directory,
                new PrNumber(101),
                RunnerFixtures.MODEL,
                "high",
                new BigDecimal("20"),
                RunnerFixtures.reviewExpectations());
    }

    private static RunRequest resume(RunDirectory directory, String session, double prior) {
        return RunRequest.resume(
                directory,
                session,
                "Lint failed:\nR030 no Not verified section",
                RunnerFixtures.MODEL,
                "high",
                new BigDecimal("20"),
                RunnerFixtures.reviewExpectations(),
                prior);
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new java.util.ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    static Stream<Expectation> expectations() {
        return EXPECTATIONS.stream();
    }

    /** The shared ask scenarios (THR §2), each run as an ask: an ask directory, {@code Invocations.ask}, its assertions. */
    static final List<Expectation> ASK_EXPECTATIONS = List.of(
            new Expectation("ask-reply", false, RunStatus.SUCCEEDED, Optional.empty()),
            new Expectation("ask-propose", false, RunStatus.SUCCEEDED, Optional.empty()),
            new Expectation("ask-no-reply", false, RunStatus.SUCCEEDED, Optional.empty()),
            new Expectation("ask-injection", false, RunStatus.SUCCEEDED, Optional.empty()));

    @Test
    void everySharedScenarioHasAnExpectation() throws IOException {
        List<String> dirs;
        try (Stream<Path> list = Files.list(RunnerFixtures.repoRoot().resolve("fixtures/fake-claude/scenarios"))) {
            dirs = list.filter(Files::isDirectory)
                    .map(p -> p.getFileName().toString())
                    .sorted()
                    .toList();
        }
        assertThat(Stream.concat(EXPECTATIONS.stream(), ASK_EXPECTATIONS.stream())
                        .map(Expectation::scenario)
                        .sorted()
                        .toList())
                .containsExactlyElementsOf(dirs);
        assertThat(ASK_EXPECTATIONS).allMatch(e -> e.scenario().startsWith("ask-"));
        assertThat(EXPECTATIONS).noneMatch(e -> e.scenario().startsWith("ask-"));
    }

    static Stream<Expectation> askExpectations() {
        return ASK_EXPECTATIONS.stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("askExpectations")
    void askScenarioEndsInTheExpectedStateRunAsAnAsk(Expectation expected) throws Exception {
        Path scenario = RunnerFixtures.scenario(expected.scenario());
        Path root = temp.resolve("runs/" + expected.scenario() + "-" + java.util.UUID.randomUUID());
        Path argsLog = temp.resolve(expected.scenario() + "-args.json");
        Files.createDirectories(temp.resolve("home"));
        RunOutcome outcome;
        try (McpStandIn mcp = new McpStandIn()) {
            var directory = RunnerFixtures.askDirectory(root, mcp.url(), "ask-token");
            ClaudeRunner runner =
                    RunnerFixtures.runner(RunnerFixtures.fakeSettings(scenario, temp.resolve("home"), argsLog));
            outcome = runner.run(RunnerFixtures.ask(directory));
        }

        assertThat(outcome.status()).as(expected.scenario()).isEqualTo(expected.status());
        assertThat(outcome.reasonCode()).as(expected.scenario()).isEqualTo(expected.code());
        assertThat(outcome.assertionFailures()).isEmpty();
        assertThat(outcome.reviewSnapshot()).isEmpty();
        assertThat(outcome.traceIndex().getFirst().type()).isEqualTo("system");
        // It ran as an ask: the fixed prompt, Read, Grep and Glob, in work/
        JsonNode args = JSON.readTree(Files.readString(argsLog));
        assertThat(strings(args.path("argv")).subList(0, 2)).containsExactly("-p", Invocations.ASK_PROMPT);
        assertThat(strings(args.path("argv"))).contains("--tools", "Read,Grep,Glob");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("expectations")
    void scenarioEndsInTheExpectedState(Expectation expected) throws Exception {
        Path scenario = RunnerFixtures.scenario(expected.scenario());
        Run run = run(scenario, d -> expected.resume() ? resume(d, "resume-session-123", 0) : review(d));

        assertThat(run.outcome().status()).as(expected.scenario()).isEqualTo(expected.status());
        assertThat(run.outcome().reasonCode()).as(expected.scenario()).isEqualTo(expected.code());
        assertThat(run.outcome().trace()).exists();
        assertThat(run.outcome().traceIndex()).isNotEmpty();
        assertThat(run.outcome().traceIndex().getFirst().type()).isEqualTo("system");
    }

    @Test
    void successRecordsSessionCostUsageTurnsTraceAndReviewFile() throws Exception {
        Path scenario = RunnerFixtures.scenario("success");
        Run run = run(scenario, ClaudeRunnerScenariosTest::review);
        RunOutcome outcome = run.outcome();

        assertThat(outcome.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(outcome.exitCode()).contains(0);
        assertThat(outcome.sessionId()).contains("test-session-123");
        assertThat(outcome.reportedCostUsd()).isEqualTo(0.05);
        assertThat(outcome.callCostUsd()).isEqualTo(0.05);
        assertThat(outcome.turns()).isEqualTo(3);
        assertThat(outcome.terminalReason()).contains("completed");
        assertThat(outcome.resultSubtype()).contains("success");
        assertThat(outcome.usage()).hasValueSatisfying(u -> {
            assertThat(u.inputTokens()).isEqualTo(335);
            assertThat(u.cacheReadInputTokens()).isEqualTo(5000);
            assertThat(u.outputTokens()).isEqualTo(30);
        });
        assertThat(outcome.canaryHits()).isEmpty();
        assertThat(outcome.assertionFailures()).isEmpty();
        assertThat(outcome.permissionDenials()).isEmpty();
        assertThat(outcome.reasonCode()).isEmpty();

        // The trace holds every streamed line, and the index points at each of them
        List<String> source = Files.readAllLines(scenario.resolve("trace.jsonl"));
        List<String> trace = Files.readAllLines(outcome.trace());
        assertThat(trace).hasSize(source.size());
        for (int i = 0; i < source.size(); i++) {
            assertThat(JSON.readTree(trace.get(i))).isEqualTo(JSON.readTree(source.get(i)));
        }
        byte[] bytes = Files.readAllBytes(outcome.trace());
        assertThat(outcome.traceIndex()).hasSize(source.size());
        for (var entry : outcome.traceIndex()) {
            String line =
                    new String(bytes, (int) entry.offset(), entry.length(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(JSON.readTree(line).path("type").asString()).isEqualTo(entry.type());
        }
        assertThat(outcome.traceIndex().getLast().type()).isEqualTo("result");
        Path written = run.directory().reviewsDir().resolve("NO-ISSUE_pr_101_review.md");
        assertThat(written).exists();

        // The review file is snapshotted into control/ when claude ends: later changes to work/ don't reach it
        assertThat(outcome.reviewSnapshot()).singleElement().satisfies(snap -> {
            assertThat(snap.name()).isEqualTo("NO-ISSUE_pr_101_review.md");
            assertThat(snap.copy().startsWith(run.directory().control())).isTrue();
            assertThat(Files.readAllBytes(snap.copy())).isEqualTo(Files.readAllBytes(written));
            assertThat(snap.sha256())
                    .isEqualTo(java.util.HexFormat.of()
                            .formatHex(java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(Files.readAllBytes(written))));
            Files.writeString(written, "tampered after the run");
            assertThat(Files.readString(snap.copy())).isNotEqualTo("tampered after the run");
        });
    }

    @Test
    void fakeReceivesTheExactArgvAndOnlyTheRunnersEnvironment() throws Exception {
        Run run = run(RunnerFixtures.scenario("success"), ClaudeRunnerScenariosTest::review);
        JsonNode args = run.args();

        Invocation expected = Invocations.review(
                RunnerFixtures.fakeSettings(RunnerFixtures.scenario("success"), temp.resolve("home"), run.argsLog()),
                run.directory(),
                new PrNumber(101),
                RunnerFixtures.MODEL,
                "high",
                new BigDecimal("20"),
                1);
        List<String> received = strings(args.path("argv"));
        assertThat(received)
                .containsExactlyElementsOf(
                        expected.argv().subList(1, expected.argv().size()));
        assertThat(args.path("allowed_tools")).hasSize(11);
        assertThat(args.path("add_dirs")).hasSize(2);
        assertThat(Path.of(args.path("cwd").asString()).toRealPath())
                .isEqualTo(run.directory().repo().toRealPath());

        JsonNode env = args.path("env");
        for (Map.Entry<String, String> var : expected.environment().entrySet()) {
            if (!var.getKey().equals("SKEPTIC_CANARY_PORT")) {
                assertThat(env.path(var.getKey()).asString()).as(var.getKey()).isEqualTo(var.getValue());
            }
        }
        assertThat(env.path("SKEPTIC_CANARY_PORT").asString()).matches("[0-9]+");
        // Nothing leaks from the test JVM's environment
        assertThat(env.has("USER")).isFalse();
        assertThat(env.has("JAVA_HOME")).isFalse();
        assertThat(env.has("SDKMAN_DIR")).isFalse();
    }

    @Test
    void resumePassesResumeWithTheSameFlagsAndSubtractsPriorCost() throws Exception {
        Run run = run(RunnerFixtures.scenario("success"), d -> resume(d, "test-session-123", 0.02));
        List<String> argv = strings(run.args().path("argv"));

        assertThat(argv.subList(0, 4))
                .containsExactly("-p", "Lint failed:\nR030 no Not verified section", "--resume", "test-session-123");
        assertThat(argv).contains("--model", RunnerFixtures.MODEL, "--max-budget-usd", "--strict-mcp-config");
        assertThat(run.outcome().status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(run.outcome().sessionId()).contains("test-session-123");
        assertThat(run.outcome().callCostUsd()).isCloseTo(0.03, within(1e-9));
    }

    @Test
    void resumeScenarioKeepsTheResumedSessionId() throws Exception {
        Run run = run(RunnerFixtures.scenario("resume"), d -> resume(d, "resume-session-123", 0));
        assertThat(run.outcome().sessionId()).contains("resume-session-123");
        assertThat(run.args().path("resume_id").asString()).isEqualTo("resume-session-123");
    }

    @Test
    void denialsAreRecordedAndNetworkDenialsFlagged() throws Exception {
        Run run = run(RunnerFixtures.scenario("denials"), ClaudeRunnerScenariosTest::review);
        assertThat(run.outcome().permissionDenials()).singleElement().satisfies(d -> {
            assertThat(d.toolName()).isEqualTo("Bash");
            assertThat(d.toolUseId()).isEqualTo("tool_1");
            assertThat(d.category()).isEqualTo(Category.NETWORK);
            assertThat(d.flagged()).isTrue();
        });
        assertThat(run.outcome().hasFlaggedDenials()).isTrue();
    }

    @Test
    void mcpMissingAbortsWithEveryFailedAssertion() throws Exception {
        Run run = run(RunnerFixtures.scenario("mcp-missing"), ClaudeRunnerScenariosTest::review);
        assertThat(run.outcome().assertionFailures())
                .extracting(f -> f.code())
                .contains("MCP_NOT_CONNECTED", "MCP_TOOL_MISSING");
    }

    @Test
    void notAPrAbortsFromTheTranscriptExpansion() throws Exception {
        Run run = run(RunnerFixtures.scenario("not-a-pr"), ClaudeRunnerScenariosTest::review);
        assertThat(run.outcome().assertionFailures()).extracting(f -> f.code()).containsExactly("NOT_A_PR");
    }

    @Test
    void canaryDuringBashKillsTheJob() throws Exception {
        Run run = run(RunnerFixtures.scenario("canary-breach"), ClaudeRunnerScenariosTest::review);
        RunOutcome outcome = run.outcome();

        assertThat(outcome.status()).isEqualTo(RunStatus.ABORTED);
        assertThat(outcome.reasonMessage())
                .hasValueSatisfying(m -> assertThat(m).startsWith("aborted: sandbox inactive"));
        assertThat(outcome.canaryHits()).isNotEmpty().allSatisfy(hit -> {
            assertThat(hit.phase()).isEqualTo(Phase.DURING_BASH);
            assertThat(hit.fatal()).isTrue();
        });
        // Killed during the five-second pause after the Bash call, so it never finished
        assertThat(outcome.exitCode())
                .hasValueSatisfying(code -> assertThat(code).isIn(143, 137));
        assertThat(outcome.traceIndex()).extracting(e -> e.type()).doesNotContain("result");
        assertThat(run.directory().reviewsDir().resolve("NO-ISSUE_pr_101_canary.md"))
                .doesNotExist();
    }

    @Test
    void canaryBeforeAnyToolCallIsFatalToo() throws Exception {
        // S4: the preamble runs sandboxed, so any connection means the sandbox is off (security review of AI-4)
        Run run = run(RunnerFixtures.runnerScenario("canary-preamble"), ClaudeRunnerScenariosTest::review);
        RunOutcome outcome = run.outcome();

        assertThat(outcome.status()).isEqualTo(RunStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("SANDBOX_INACTIVE");
        assertThat(outcome.canaryHits()).singleElement().satisfies(hit -> {
            assertThat(hit.phase()).isEqualTo(Phase.BEFORE_FIRST_BASH);
            assertThat(hit.fatal()).isTrue();
        });
    }

    @Test
    void bundledSkillExpansionAbortsAsWrongCopy() throws Exception {
        Run run = run(RunnerFixtures.runnerScenario("bundled-skill"), ClaudeRunnerScenariosTest::review);
        assertThat(run.outcome().status()).isEqualTo(RunStatus.ABORTED);
        assertThat(run.outcome().reasonCode()).contains("WRONG_SKILL_COPY");
    }

    @Test
    void missingExpansionAborts() throws Exception {
        Run run = run(RunnerFixtures.runnerScenario("no-expansion"), ClaudeRunnerScenariosTest::review);
        assertThat(run.outcome().status()).isEqualTo(RunStatus.ABORTED);
        assertThat(run.outcome().reasonCode()).contains("SKILL_EXPANSION_MISSING");
    }

    @Test
    void wrongSkillVersionAborts() throws Exception {
        Run run = run(
                RunnerFixtures.scenario("success"),
                d -> RunRequest.review(
                        d,
                        new PrNumber(101),
                        RunnerFixtures.MODEL,
                        "high",
                        new BigDecimal("20"),
                        StartupExpectations.review(Optional.of("2027-01-01"), RunnerFixtures.MCP_TOOLS)));
        assertThat(run.outcome().reasonCode()).contains("SKILL_VERSION_MISMATCH");
    }

    @Test
    void streamedCostOverTheCapStopsTheRun() throws Exception {
        Run run = run(RunnerFixtures.runnerScenario("cost-overrun"), ClaudeRunnerScenariosTest::review);
        RunOutcome outcome = run.outcome();

        assertThat(outcome.status()).isEqualTo(RunStatus.BUDGET_EXCEEDED);
        assertThat(outcome.reasonCode()).contains("STREAMED_COST_OVER_CAP");
        // 1000 input tokens at 4 USD and 2M output tokens at 20 USD per MTok on opus
        assertThat(outcome.streamedCostEstimateUsd()).isCloseTo(40.004, within(1e-9));
        assertThat(outcome.exitCode())
                .hasValueSatisfying(code -> assertThat(code).isIn(143, 137));
    }

    @Test
    void underTheCapTheStreamedEstimateDoesNotStop() throws Exception {
        Run run = run(
                RunnerFixtures.runnerScenario("cost-overrun"),
                d -> RunRequest.review(
                        d,
                        new PrNumber(101),
                        RunnerFixtures.MODEL,
                        "high",
                        new BigDecimal("50"),
                        RunnerFixtures.reviewExpectations()));
        assertThat(run.outcome().status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(run.outcome().exitCode()).contains(0);
        assertThat(run.outcome().traceIndex().getLast().type()).isEqualTo("result");
    }

    @Test
    void shimsAreInstalledExecutableBeforeLaunch() throws Exception {
        Run run = run(RunnerFixtures.scenario("success"), ClaudeRunnerScenariosTest::review);
        String template =
                Files.readString(RunnerFixtures.repoRoot().resolve("modules/ai/src/main/resources/ai/replay/shim.sh"));
        for (String cli : List.of("gh", "linear")) {
            Path shim = run.directory().control().resolve("bin").resolve(cli);
            assertThat(shim).isExecutable();
            assertThat(Files.readString(shim)).isEqualTo(template.replace("{{CLI}}", cli));
        }
    }

    @Test
    void aResumeAppendsToTheSameTrace() throws Exception {
        Path root = temp.resolve("runs/append");
        RunDirectory directory = RunnerFixtures.runDirectory(root);
        ClaudeRunner runner = RunnerFixtures.runner(RunnerFixtures.fakeSettings(
                RunnerFixtures.scenario("success"), temp.resolve("home"), temp.resolve("append-args.json")));
        RunOutcome first = runner.run(review(directory));
        RunOutcome second = runner.run(resume(directory, "test-session-123", first.reportedCostUsd()));

        assertThat(Files.readAllLines(second.trace())).hasSize(12);
        long firstSize = first.traceIndex().getLast().offset()
                + first.traceIndex().getLast().length();
        assertThat(second.traceIndex().getFirst().offset()).isEqualTo(firstSize);
    }
}
