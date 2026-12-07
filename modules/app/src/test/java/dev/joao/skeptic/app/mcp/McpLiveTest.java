package dev.joao.skeptic.app.mcp;

import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_A;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The real {@code claude} CLI against the app on a random port: {@code system/init} lists the {@code skeptic} server
 * as connected with the read and submit tools, and a {@code github_pr} call returns PR A. Costs money (Vertex), so it runs only
 * through {@code :app:liveTest}. {@code SKEPTIC_CLAUDE} overrides the binary, {@code SKEPTIC_VERTEX_PROJECT} the
 * project.
 */
@Tag("live")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(McpTestBeans.class)
class McpLiveTest {

    private static final List<String> SERVED_TOOLS = List.of(
            "facts",
            "ci_log",
            "history",
            "github_pr",
            "github_threads",
            "github_checks",
            "linear_issue",
            "source",
            "grep",
            "submit_finding",
            "submit_disposition",
            "submit_hint");

    private final JsonMapper json = JsonMapper.builder().build();

    @LocalServerPort
    int port;

    @Autowired
    TokenIssuer issuer;

    @Test
    void claudeConnectsListsTheToolsAndCallsOne(@TempDir Path dir) throws Exception {
        String home = System.getProperty("user.home");
        Path claude = Path.of(System.getenv().getOrDefault("SKEPTIC_CLAUDE", home + "/.local/bin/claude"));
        assumeTrue(Files.isExecutable(claude), "no claude binary at " + claude);

        BearerToken token = issuer.issue(SCOPE_A, Duration.ofMinutes(10));
        Path config = Files.createDirectory(dir.resolve("config"));
        Path mcpJson = dir.resolve("mcp.json");
        ObjectNode server = json.createObjectNode();
        server.putObject("mcpServers")
                .putObject("skeptic")
                .put("type", "http")
                .put("url", "http://127.0.0.1:" + port + McpController.PATH)
                .putObject("headers")
                .put("Authorization", "Bearer " + token.value());
        Files.writeString(mcpJson, json.writeValueAsString(server));
        Files.setPosixFilePermissions(mcpJson, PosixFilePermissions.fromString("rw-------"));

        ProcessResult result = ProcessRunners.jdk()
                .run(ProcessSpec.of(
                                claude.toString(),
                                "-p",
                                "Call the mcp__skeptic__github_pr tool once, then reply with only the PR title.",
                                "--output-format",
                                "stream-json",
                                "--verbose",
                                "--mcp-config",
                                mcpJson.toString(),
                                "--strict-mcp-config",
                                "--permission-mode",
                                "dontAsk",
                                "--allowedTools",
                                "mcp__skeptic",
                                "--max-budget-usd",
                                "1")
                        .in(dir)
                        .cleanEnvironment()
                        .env(Map.of(
                                "HOME",
                                home,
                                "PATH",
                                "/opt/homebrew/bin:/usr/bin:/bin",
                                "CLAUDE_CONFIG_DIR",
                                config.toString(),
                                "CLAUDE_CODE_USE_VERTEX",
                                "1",
                                "ANTHROPIC_VERTEX_PROJECT_ID",
                                System.getenv().getOrDefault("SKEPTIC_VERTEX_PROJECT", "cmp-opal-dev-tbon"),
                                "CLOUD_ML_REGION",
                                "global"))
                        .timeout(Duration.ofMinutes(4))
                        .build());

        List<JsonNode> events = new ArrayList<>();
        for (String line : result.stdoutText().split("\n")) {
            if (line.startsWith("{")) {
                events.add(json.readTree(line));
            }
        }
        JsonNode init = events.stream()
                .filter(e -> "system".equals(e.path("type").asString())
                        && "init".equals(e.path("subtype").asString()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no system/init: " + result.stderrText()));
        JsonNode last = events.getLast();
        System.out.println(
                "APP-5 live test cost USD: " + last.path("total_cost_usd").asString("unknown"));

        assertThat(init.path("mcp_servers").toString()).contains("{\"name\":\"skeptic\",\"status\":\"connected\"");
        List<String> tools = new ArrayList<>();
        init.path("tools").forEach(tool -> tools.add(tool.asString()));
        for (String tool : SERVED_TOOLS) {
            assertThat(tools).contains("mcp__skeptic__" + tool);
        }
        assertThat(tools.stream().filter(t -> t.startsWith("mcp__skeptic__"))).hasSize(SERVED_TOOLS.size());

        String toolResults = events.stream()
                .filter(e -> "user".equals(e.path("type").asString()))
                .map(JsonNode::toString)
                .reduce("", String::concat);
        assertThat(toolResults).contains("tool_result").contains("Title of A").doesNotContain("Title of B");
        assertThat(last.path("type").asString()).isEqualTo("result");
        assertThat(last.path("is_error").asBoolean(true)).isFalse();
        assertThat(result.stdoutText() + result.stderrText()).doesNotContain(token.value());
    }
}
