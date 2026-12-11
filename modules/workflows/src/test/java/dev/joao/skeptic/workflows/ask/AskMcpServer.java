package dev.joao.skeptic.workflows.ask;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.mcp.ask.AskToolRegistry;
import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A loopback stand-in for Skeptic's {@code /mcp} as THR-5 will route it (mcp README, "What the transport does"): the
 * bearer token is resolved with {@link TokenIssuer#validateAsk}, and the call goes to that job's {@link AskToolRegistry}
 * over the real {@link AskSink}. A token that resolves to no ask is refused before any tool. Every call is recorded with
 * what it answered.
 */
final class AskMcpServer implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * One call received.
     *
     * @param job the job its token resolved to, empty when it resolved to none
     * @param result what the registry answered, empty when the call was refused before it
     */
    record Received(Optional<JobId> job, String tool, JsonNode arguments, Optional<ToolResult> result) {
        /** {@code accepted} or {@code rejected} for a call that reached a handler, else the error code. */
        String status() {
            if (result.isEmpty()) {
                return "unauthorized";
            }
            return result.get()
                    .data()
                    .map(d -> d.path("status").asString())
                    .orElseGet(() -> result.get().error().orElseThrow().code());
        }
    }

    private final HttpServer server;
    private final TokenIssuer tokens;
    private final AskSink sink;
    private final AskTools.Sources sources;
    private final Map<JobId, AskToolRegistry> registries = new ConcurrentHashMap<>();
    private final List<Received> received = new ArrayList<>();

    AskMcpServer(TokenIssuer tokens, AskSink sink, AskTools.Sources sources) throws IOException {
        this.tokens = tokens;
        this.sink = sink;
        this.sources = sources;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/mcp", this::serve);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    List<Received> received() {
        synchronized (received) {
            return List.copyOf(received);
        }
    }

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            JsonNode body = JSON.readTree(exchange.getRequestBody().readAllBytes());
            String tool = body.at("/params/name").asString();
            JsonNode arguments = body.at("/params/arguments");
            Optional<AskScope> scope = scope(exchange.getRequestHeaders().getFirst("Authorization"));
            ObjectNode answer = JSON.createObjectNode()
                    .put("jsonrpc", "2.0")
                    .put("id", body.path("id").asInt());
            if (scope.isEmpty()) {
                synchronized (received) {
                    received.add(new Received(Optional.empty(), tool, arguments, Optional.empty()));
                }
                answer.putObject("error").put("code", -32001).put("message", "unauthorized");
                send(exchange, 401, answer);
                return;
            }
            AskToolRegistry registry = registries.computeIfAbsent(
                    scope.get().job(),
                    job -> AskTools.createRegistry(
                            scope.get(), sink, sources, JSON, ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES));
            ToolResult result = registry.call(scope.get(), tool, arguments);
            synchronized (received) {
                received.add(new Received(Optional.of(scope.get().job()), tool, arguments, Optional.of(result)));
            }
            String text = result.data()
                    .map(JSON::writeValueAsString)
                    .orElseGet(
                            () -> "{\"error\":\"" + result.error().orElseThrow().code() + "\"}");
            answer.putObject("result")
                    .putArray("content")
                    .addObject()
                    .put("type", "text")
                    .put("text", text);
            send(exchange, 200, answer);
        }
    }

    private Optional<AskScope> scope(@Nullable String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return Optional.empty();
        }
        try {
            return tokens.validateAsk(new BearerToken(authorization.substring("Bearer ".length())));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static void send(HttpExchange exchange, int status, JsonNode answer) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(answer);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
