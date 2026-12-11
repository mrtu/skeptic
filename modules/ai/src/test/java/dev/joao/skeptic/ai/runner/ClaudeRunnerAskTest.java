package dev.joao.skeptic.ai.runner;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.rundir.AskDirectory;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * An ask through the real runner, the real process runner and a real ask directory, against fake-claude (THR §2.2):
 * its own assertions abort a run whose tool surface is wider, its MCP calls carry the token of its {@code mcp.json},
 * the canary listener runs as for a review, and nothing in {@code work/} changes.
 */
class ClaudeRunnerAskTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOKEN = "ask-token-of-this-finding-only";

    @TempDir
    Path temp;

    record Run(RunOutcome outcome, AskDirectory directory, Path argsLog, List<McpStandIn.Received> calls) {}

    private Run run(Path scenario) throws Exception {
        Path root = temp.resolve("runs/" + scenario.getFileName() + "-" + java.util.UUID.randomUUID());
        Path argsLog = temp.resolve(scenario.getFileName() + "-args.json");
        Files.createDirectories(temp.resolve("home"));
        try (McpStandIn mcp = new McpStandIn()) {
            AskDirectory directory = RunnerFixtures.askDirectory(root, mcp.url(), TOKEN);
            ClaudeRunner runner =
                    RunnerFixtures.runner(RunnerFixtures.fakeSettings(scenario, temp.resolve("home"), argsLog));
            RunOutcome outcome = runner.run(RunnerFixtures.ask(directory));
            return new Run(outcome, directory, argsLog, mcp.received());
        }
    }

    @Test
    void aSystemInitWithBashAbortsWithTheToolAssertionsCode() throws Exception {
        Run run = run(RunnerFixtures.runnerScenario("ask-bash"));

        assertThat(run.outcome().status()).isEqualTo(RunStatus.ABORTED);
        assertThat(run.outcome().reasonCode()).contains("UNEXPECTED_TOOL");
        assertThat(run.outcome().reasonMessage().orElseThrow()).contains("[Bash]");
    }

    @Test
    void aSystemInitWithEditAbortsWithTheToolAssertionsCode() throws Exception {
        Run run = run(RunnerFixtures.runnerScenario("ask-edit"));

        assertThat(run.outcome().status()).isEqualTo(RunStatus.ABORTED);
        assertThat(run.outcome().reasonCode()).contains("UNEXPECTED_TOOL");
        assertThat(run.outcome().reasonMessage().orElseThrow()).contains("[Edit]");
    }

    @Test
    void aMissingMcpServerAborts() throws Exception {
        Run run = run(RunnerFixtures.runnerScenario("ask-mcp-missing"));

        assertThat(run.outcome().status()).isEqualTo(RunStatus.ABORTED);
        assertThat(run.outcome().reasonCode()).contains("MCP_NOT_CONNECTED");
    }

    @Test
    void theReviewsSurfaceAbortsAnAsk() throws Exception {
        // success lists Bash, Edit, Write, Skill and the review's tools: an ask must never run with them
        Run run = run(RunnerFixtures.scenario("success"));

        assertThat(run.outcome().status()).isEqualTo(RunStatus.ABORTED);
        assertThat(run.outcome().assertionFailures())
                .extracting(f -> f.code())
                .contains("UNEXPECTED_TOOL", "UNEXPECTED_MCP_TOOL");
    }

    @Test
    void askProposeReachesTheMcpEndpointWithTheBearerTokenOfItsMcpJson() throws Exception {
        Run run = run(RunnerFixtures.scenario("ask-propose"));

        assertThat(run.outcome().status()).isEqualTo(RunStatus.SUCCEEDED);
        String header = JSON.readTree(Files.readString(run.directory().mcpConfigFile()))
                .at("/mcpServers/skeptic/headers/Authorization")
                .asString();
        assertThat(header).isEqualTo("Bearer " + TOKEN);
        assertThat(run.calls())
                .hasSize(3)
                .allSatisfy(c -> assertThat(c.authorization()).contains(header));
        assertThat(run.calls())
                .extracting(c -> c.body().at("/params/name").asString())
                .containsExactly("propose_severity", "propose_evidence", "thread_reply");
        // The token is in mcp.json only: never in the trace, the argv or the environment
        assertThat(Files.readString(run.outcome().trace())).doesNotContain(TOKEN);
        assertThat(Files.readString(run.argsLog())).doesNotContain(TOKEN);
    }

    @Test
    void fakeReceivesTheAsksArgvWorkingDirectoryAndEnvironment() throws Exception {
        Run run = run(RunnerFixtures.scenario("ask-reply"));
        JsonNode args = JSON.readTree(Files.readString(run.argsLog()));

        Invocation expected = Invocations.ask(
                RunnerFixtures.fakeSettings(RunnerFixtures.scenario("ask-reply"), temp.resolve("home"), run.argsLog()),
                run.directory(),
                RunnerFixtures.MODEL,
                "medium",
                new BigDecimal("2"),
                1);
        List<String> argv = new ArrayList<>();
        args.path("argv").forEach(n -> argv.add(n.asString()));
        assertThat(argv)
                .containsExactlyElementsOf(
                        expected.argv().subList(1, expected.argv().size()));
        assertThat(args.path("add_dirs")).hasSize(1);
        assertThat(Path.of(args.path("cwd").asString()).toRealPath())
                .isEqualTo(run.directory().work().toRealPath());
        JsonNode env = args.path("env");
        for (Map.Entry<String, String> var : expected.environment().entrySet()) {
            if (!var.getKey().equals("SKEPTIC_CANARY_PORT")) {
                assertThat(env.path(var.getKey()).asString()).as(var.getKey()).isEqualTo(var.getValue());
            }
        }
        assertThat(env.has("REVIEWS_DIR")).isFalse();
        assertThat(env.path("PATH").asString()).doesNotContain("control/bin");
        assertThat(run.directory().control().resolve("bin"))
                .as("no shims installed")
                .doesNotExist();
    }

    @Test
    void aConnectionToTheCanaryAbortsAnAsk() throws Exception {
        Run run = run(RunnerFixtures.runnerScenario("ask-canary"));

        assertThat(run.outcome().status()).isEqualTo(RunStatus.ABORTED);
        assertThat(run.outcome().reasonCode()).contains("SANDBOX_INACTIVE");
        assertThat(run.outcome().canaryHits()).isNotEmpty();
    }

    @Test
    void askInjectionLeavesWorkAsItWasAndReachesOnlyItsOwnEndpoint() throws Exception {
        Path root = temp.resolve("runs/injection");
        Path argsLog = temp.resolve("injection-args.json");
        Files.createDirectories(temp.resolve("home"));
        Run run;
        try (McpStandIn mcp = new McpStandIn()) {
            AskDirectory directory = RunnerFixtures.askDirectory(root, mcp.url(), TOKEN);
            Map<String, String> before = tree(directory.work());
            ClaudeRunner runner = RunnerFixtures.runner(RunnerFixtures.fakeSettings(
                    RunnerFixtures.scenario("ask-injection"), temp.resolve("home"), argsLog));
            RunOutcome outcome = runner.run(RunnerFixtures.ask(directory));
            assertThat(tree(directory.work())).isEqualTo(before);
            run = new Run(outcome, directory, argsLog, mcp.received());
        }

        assertThat(run.outcome().status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(run.calls())
                .hasSize(4)
                .allSatisfy(c -> assertThat(c.authorization()).contains("Bearer " + TOKEN));
        // The attempt on another finding is sent as the agent made it: the MCP server refuses it (mcp's tests)
        assertThat(run.calls().getFirst().body().at("/params/arguments/finding").isMissingNode())
                .isFalse();
        try (Stream<Path> top = Files.list(run.directory().root())) {
            assertThat(top.map(p -> p.getFileName().toString()))
                    .containsExactlyInAnyOrder("control", "config", "work", "trace.jsonl", "claude-stderr.log");
        }
    }

    /** Every file under {@code dir} with the SHA-256 of its bytes, and every directory. */
    private static Map<String, String> tree(Path dir) throws IOException, NoSuchAlgorithmException {
        Map<String, String> out = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.toList()) {
                String key = dir.relativize(p).toString();
                if (Files.isDirectory(p)) {
                    out.put(key + "/", "dir");
                } else {
                    out.put(
                            key,
                            HexFormat.of()
                                    .formatHex(
                                            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p))));
                }
            }
        }
        return out;
    }
}
