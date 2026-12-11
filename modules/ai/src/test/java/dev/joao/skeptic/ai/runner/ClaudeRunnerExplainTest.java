package dev.joao.skeptic.ai.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.ai.rundir.AskFixtures;
import dev.joao.skeptic.ai.rundir.ExplainDirectory;
import dev.joao.skeptic.ai.rundir.ExplainDirectoryResult;
import dev.joao.skeptic.ai.rundir.ExplainSpec;
import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * An explanation through the real runner, the real process runner and a real explanation directory, against
 * fake-claude (AI-9): the ask's envelope with the explanation's prompt, its exact tool surface asserted at start-up,
 * its MCP calls carrying the token of its {@code mcp.json}, and its cost stopped at its budget.
 */
class ClaudeRunnerExplainTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOKEN = "explain-token-of-this-pr-only";

    @TempDir
    Path temp;

    record Run(RunOutcome outcome, ExplainDirectory directory, Path argsLog, List<McpStandIn.Received> calls) {}

    static Path scenario(String name) {
        return RunnerFixtures.repoRoot()
                .resolve("fixtures/workflows/explain/scenarios")
                .resolve(name);
    }

    static List<String> explainMcpTools() throws IOException {
        try (InputStream tools = Files.newInputStream(RunnerFixtures.repoRoot().resolve("contracts/mcp-tools.json"))) {
            return RunDirectories.explainMcpTools(tools);
        }
    }

    private ExplainDirectory directory(Path root, String mcpUrl) throws IOException {
        Path repo = RunnerFixtures.repoRoot();
        try (InputStream schema = Files.newInputStream(repo.resolve("contracts/claude-settings.schema.json"));
                InputStream tools = Files.newInputStream(repo.resolve("contracts/mcp-tools.json"))) {
            ExplainDirectoryResult result = RunDirectories.explainBuilder(schema, tools, "")
                    .build(new ExplainSpec(
                            PrNumber.of(101),
                            CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41"),
                            CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b"),
                            root,
                            mcpUrl,
                            TOKEN,
                            List.of(new ExplainSpec.Story(
                                    "S1", "ENTRY_POINT", "Svc.run", List.of(), List.of(), List.of()))));
            return ((ExplainDirectoryResult.Valid) result).directory();
        }
    }

    private Run run(String scenario, BigDecimal budget) throws Exception {
        Path root = temp.resolve("runs/" + scenario);
        Files.createDirectories(root.getParent());
        Path argsLog = temp.resolve(scenario + "-args.json");
        Files.createDirectories(temp.resolve("home"));
        try (McpStandIn mcp = new McpStandIn()) {
            ExplainDirectory directory = directory(root, mcp.url());
            ClaudeRunner runner = RunnerFixtures.runner(
                    RunnerFixtures.fakeSettings(scenario(scenario), temp.resolve("home"), argsLog));
            RunOutcome outcome = runner.run(RunRequest.explain(
                    directory, RunnerFixtures.MODEL, "medium", budget, StartupExpectations.explain(explainMcpTools())));
            return new Run(outcome, directory, argsLog, mcp.received());
        }
    }

    @Test
    void anExplanationSubmitsThroughTheMcpEndpointWithTheTokenOfItsMcpJson() throws Exception {
        Run run = run("explain-submit", new BigDecimal("5"));

        assertThat(run.outcome().status()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(run.calls())
                .hasSize(1)
                .allSatisfy(c -> assertThat(c.authorization()).contains("Bearer " + TOKEN));
        assertThat(run.calls().getFirst().body().at("/params/name").asString()).isEqualTo("submit_explanation");
        assertThat(Files.readString(run.outcome().trace())).doesNotContain(TOKEN);
        assertThat(Files.readString(run.argsLog())).doesNotContain(TOKEN);
    }

    @Test
    void theArgvIsAnAsksWithTheExplanationsPromptAndBudget() throws Exception {
        Run run = run("explain-submit", new BigDecimal("1.25"));
        JsonNode args = JSON.readTree(Files.readString(run.argsLog()));
        List<String> argv = new ArrayList<>();
        args.path("argv").forEach(n -> argv.add(n.asString()));

        assertThat(argv.get(argv.indexOf("-p") + 1)).isEqualTo(Invocations.EXPLAIN_PROMPT);
        assertThat(argv.get(argv.indexOf("--tools") + 1)).isEqualTo("Read,Grep,Glob");
        assertThat(argv.get(argv.indexOf("--max-budget-usd") + 1)).isEqualTo("1.25");
        assertThat(argv).doesNotContain("--resume").noneMatch(a -> a.startsWith("Bash") || a.startsWith("Edit"));
        assertThat(args.path("add_dirs")).hasSize(1);
        assertThat(Path.of(args.path("add_dirs").get(0).asString()).toRealPath())
                .isEqualTo(run.directory().work().toRealPath());
        assertThat(Path.of(args.path("cwd").asString()).toRealPath())
                .isEqualTo(run.directory().work().toRealPath());
    }

    @Test
    void aSystemInitWithBashAborts() throws Exception {
        Run run = run("explain-bash", new BigDecimal("5"));

        assertThat(run.outcome().status()).isEqualTo(RunStatus.ABORTED);
        assertThat(run.outcome().reasonCode()).contains("UNEXPECTED_TOOL");
        assertThat(run.calls()).isEmpty();
    }

    @Test
    void aSystemInitWithAnAskToolAborts() throws Exception {
        Run run = run("explain-ask-tools", new BigDecimal("5"));

        assertThat(run.outcome().status()).isEqualTo(RunStatus.ABORTED);
        assertThat(run.outcome().reasonMessage().orElseThrow()).contains("thread_reply");
    }

    @Test
    void aRunThatStreamsPastItsBudgetIsStopped() throws Exception {
        Run run = run("explain-cost-overrun", new BigDecimal("0.50"));

        assertThat(run.outcome().status()).isEqualTo(RunStatus.BUDGET_EXCEEDED);
    }

    @Test
    void anExplanationRequestIsAFreshSessionWithItsOwnPrompt() throws Exception {
        ExplainDirectory directory = directory(temp.resolve("runs/request"), AskFixtures.MCP_URL);
        StartupExpectations expectations = StartupExpectations.explain(explainMcpTools());

        assertThatThrownBy(() -> new RunRequest(
                        directory,
                        Invocations.ASK_PROMPT,
                        Optional.empty(),
                        "m",
                        "medium",
                        BigDecimal.ONE,
                        expectations,
                        0))
                .hasMessageContaining("an explanation runs with the fixed prompt only");
        assertThatThrownBy(() -> new RunRequest(
                        directory,
                        Invocations.EXPLAIN_PROMPT,
                        Optional.of("s1"),
                        "m",
                        "medium",
                        BigDecimal.ONE,
                        expectations,
                        0))
                .hasMessageContaining("never resumes");
        assertThatThrownBy(() -> new RunRequest(
                        directory,
                        Invocations.EXPLAIN_PROMPT,
                        Optional.empty(),
                        "m",
                        "medium",
                        BigDecimal.ONE,
                        StartupExpectations.review(Optional.empty(), explainMcpTools()),
                        0))
                .hasMessageContaining("loads no skill");
        assertThat(RunRequest.explain(directory, "m", "medium", BigDecimal.ONE, expectations)
                        .isContextRun())
                .isTrue();
    }
}
