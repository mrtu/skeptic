package dev.joao.skeptic.ai.runner;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * A loopback stand-in for Skeptic's {@code /mcp}, for runs whose scenario sends {@code mcp_calls}: it records each
 * request with its {@code Authorization} header and answers every call accepted. No run of the tests ever reaches a
 * real Skeptic on its port.
 */
final class McpStandIn implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** One request received. */
    record Received(Optional<String> authorization, JsonNode body) {}

    private final HttpServer server;
    private final List<Received> received = new ArrayList<>();

    McpStandIn() throws IOException {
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

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    List<Received> received() {
        synchronized (received) {
            return List.copyOf(received);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
