package dev.joao.skeptic.workflows.explain;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.explain.ExplainScope;
import dev.joao.skeptic.mcp.explain.ExplainSink;
import dev.joao.skeptic.mcp.explain.ExplainToolRegistry;
import dev.joao.skeptic.mcp.explain.ExplainTools;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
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
 * A loopback stand-in for Skeptic's {@code /mcp} as the app routes an explain token (AI-9): the bearer token is
 * resolved with {@link TokenIssuer#validateExplain}, and the call goes to that job's {@link ExplainToolRegistry} over
 * the real {@link ExplainSink}. A token that resolves to no explanation is refused before any tool. Every call is
 * recorded with what it answered. The app's own transport is proven end to end in its {@code ExplainEndToEndTest}.
 */
final class ExplainMcpServer implements AutoCloseable {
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
    private final ExplainSink sink;
    private final AskTools.Sources sources;
    private final Map<JobId, ExplainToolRegistry> registries = new ConcurrentHashMap<>();
    private final List<Received> received = new ArrayList<>();

    /** Where {@code submit_graph_note} stores, when set: the registry then serves it (REF-4). */
    volatile Optional<GraphNoteSink> graphNotes = Optional.empty();

    ExplainMcpServer(TokenIssuer tokens, ExplainSink sink, AskTools.Sources sources) throws IOException {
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

    /** What a call with {@code token} gets now, as the agent's next call would. */
    Optional<ExplainScope> resolve(String token) {
        return scope("Bearer " + token);
    }

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            JsonNode body = JSON.readTree(exchange.getRequestBody().readAllBytes());
            String tool = body.at("/params/name").asString();
            JsonNode arguments = body.at("/params/arguments");
            Optional<ExplainScope> scope = scope(exchange.getRequestHeaders().getFirst("Authorization"));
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
            ExplainToolRegistry registry = registries.computeIfAbsent(
                    scope.get().job(),
                    job -> ExplainTools.createRegistry(
                            scope.get(), sink, sources, graphNotes, JSON, ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES));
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

    private Optional<ExplainScope> scope(@Nullable String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return Optional.empty();
        }
        try {
            return tokens.validateExplain(new BearerToken(authorization.substring("Bearer ".length())));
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
