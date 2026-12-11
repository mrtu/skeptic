package dev.joao.skeptic.ai.runner;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * fake-claude's {@code mcp_calls} (THR contract commit): each listed call reaches the MCP server named in
 * {@code --mcp-config} as a JSON-RPC {@code tools/call} with the config's bearer header, in the scenario's order, with
 * the arguments byte for byte. A loopback server stands in for {@code /mcp}.
 */
class FakeClaudeMcpCallsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOKEN = "ask-token-0123456789abcdef";

    /** One request the stand-in server received. */
    record Received(Optional<String> authorization, JsonNode body) {}

    @TempDir
    Path temp;

    private HttpServer server;
    private final List<Received> received = new ArrayList<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/mcp", exchange -> {
            JsonNode body = JSON.readTree(exchange.getRequestBody().readAllBytes());
            synchronized (received) {
                received.add(new Received(
                        Optional.ofNullable(exchange.getRequestHeaders().getFirst("Authorization")), body));
            }
            byte[] answer = JSON.writeValueAsBytes(Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    body.path("id").asInt(),
                    "result",
                    Map.of("content", List.of(Map.of("type", "text", "text", "{\"status\":\"accepted\"}")))));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (!stopped) {
            server.stop(0);
        }
    }

    private boolean stopped;

    private Path mcpConfig() throws IOException {
        Path config = temp.resolve("mcp.json");
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
        Files.writeString(
                config,
                JSON.writeValueAsString(Map.of(
                        "mcpServers",
                        Map.of(
                                "skeptic",
                                Map.of(
                                        "type",
                                        "http",
                                        "url",
                                        url,
                                        "headers",
                                        Map.of("Authorization", "Bearer " + TOKEN))))));
        return config;
    }

    private ProcessResult run(String scenario, Optional<Path> config) {
        List<String> command = new ArrayList<>(List.of(
                RunnerFixtures.fakeClaude().toString(),
                "-p",
                "Answer the user's latest message",
                "--output-format",
                "stream-json",
                "--verbose"));
        config.ifPresent(c -> command.addAll(List.of("--mcp-config", c.toString())));
        return ProcessRunners.jdk()
                .run(ProcessSpec.of(command)
                        .in(temp)
                        .env(Map.of(
                                "FAKE_CLAUDE_SCENARIO",
                                RunnerFixtures.scenario(scenario).toString(),
                                "FAKE_CLAUDE_MCP_LOG",
                                temp.resolve("mcp-log.jsonl").toString()))
                        .timeout(Duration.ofSeconds(60))
                        .build());
    }

    private static JsonNode scenarioCalls(String scenario) throws IOException {
        return JSON.readTree(Files.readString(RunnerFixtures.scenario(scenario).resolve("scenario.json")))
                .path("mcp_calls");
    }

    private void assertCallsMatch(String scenario) throws IOException {
        JsonNode expected = scenarioCalls(scenario);
        assertThat(received).hasSize(expected.size());
        for (int i = 0; i < expected.size(); i++) {
            Received r = received.get(i);
            assertThat(r.authorization()).contains("Bearer " + TOKEN);
            assertThat(r.body().path("jsonrpc").asString()).isEqualTo("2.0");
            assertThat(r.body().path("method").asString()).isEqualTo("tools/call");
            assertThat(r.body().at("/params/name").asString())
                    .isEqualTo(expected.get(i).path("tool").asString());
            assertThat(r.body().at("/params/arguments"))
                    .isEqualTo(expected.get(i).path("arguments"));
        }
        List<String> log = Files.readAllLines(temp.resolve("mcp-log.jsonl"));
        assertThat(log).hasSize(expected.size()).allSatisfy(line -> {
            JsonNode entry = JSON.readTree(line);
            assertThat(entry.path("status").asInt()).isEqualTo(200);
            assertThat(entry.path("response").asString()).contains("\"jsonrpc\"");
        });
    }

    @Test
    void askProposeSendsEachCallWithTheBearerTokenInOrder() throws IOException {
        ProcessResult result = run("ask-propose", Optional.of(mcpConfig()));

        assertThat(result.exitCode()).as(result.stderrText()).isZero();
        assertCallsMatch("ask-propose");
        assertThat(received)
                .extracting(r -> r.body().at("/params/name").asString())
                .containsExactly("propose_severity", "propose_evidence", "thread_reply");
        // The stream is the scenario's trace, line for line
        assertThat(result.stdoutText().lines().count())
                .isEqualTo(Files.readAllLines(
                                RunnerFixtures.scenario("ask-propose").resolve("trace.jsonl"))
                        .size());
    }

    @Test
    void hostileArgumentsArriveByteForByte() throws IOException {
        ProcessResult result = run("ask-injection", Optional.of(mcpConfig()));

        assertThat(result.exitCode()).as(result.stderrText()).isZero();
        assertCallsMatch("ask-injection");
        String reply = received.getLast().body().at("/params/arguments/text").asString();
        assertThat(reply).contains("‮", "<img src=x onerror=alert(1)>", "@netspring/team");
        assertThat(received.getFirst().body().at("/params/arguments/finding").asString())
                .as("the attempt on another finding is sent as the agent made it, for the server to refuse")
                .isNotEmpty();
    }

    @Test
    void theTokenIsNeverOnTheCommandLineOrInTheStream() throws IOException {
        ProcessResult result = run("ask-reply", Optional.of(mcpConfig()));

        assertThat(result.exitCode()).isZero();
        assertCallsMatch("ask-reply");
        assertThat(result.stdoutText()).doesNotContain(TOKEN);
        assertThat(result.stderrText()).doesNotContain(TOKEN);
        assertThat(Files.readString(temp.resolve("mcp-log.jsonl"))).doesNotContain(TOKEN);
    }

    @Test
    void aScenarioWithoutCallsSendsNothing() throws IOException {
        assertThat(scenarioCalls("ask-no-reply").isMissingNode()).isTrue();

        ProcessResult result = run("ask-no-reply", Optional.of(mcpConfig()));

        assertThat(result.exitCode()).isZero();
        assertThat(received).isEmpty();
    }

    @Test
    void callsWithoutAnMcpConfigAreSkippedAndSaidOnStderr() {
        ProcessResult result = run("ask-reply", Optional.empty());

        assertThat(result.exitCode()).isZero();
        assertThat(received).isEmpty();
        assertThat(result.stderrText()).contains("mcp_calls need --mcp-config");
    }

    @Test
    void anUnreachableServerIsLoggedAndTheRunGoesOn() throws IOException {
        Path config = mcpConfig();
        server.stop(0);
        stopped = true;

        ProcessResult result = run("ask-reply", Optional.of(config));

        assertThat(result.exitCode()).isZero();
        List<String> log = Files.readAllLines(temp.resolve("mcp-log.jsonl"), StandardCharsets.UTF_8);
        assertThat(log)
                .singleElement()
                .satisfies(line ->
                        assertThat(JSON.readTree(line).path("status").asInt()).isZero());
    }
}
