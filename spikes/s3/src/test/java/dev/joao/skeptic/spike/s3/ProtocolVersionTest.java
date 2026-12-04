package dev.joao.skeptic.spike.s3;

import dev.joao.skeptic.spike.s3.auth.JobContext;
import dev.joao.skeptic.spike.s3.auth.TokenStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests which MCP protocol versions the HTTP transport accepts with raw HTTP requests.
 * <p>
 * This tests the actual wire protocol to establish facts about what the MCP SDK transport accepts or rejects.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProtocolVersionTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TokenStore tokenStore;

    private String validToken;
    private HttpClient httpClient;

    @BeforeEach
    void setUp() {
        validToken = "test-token-" + System.currentTimeMillis();
        tokenStore.register(validToken, new JobContext("job-123", 18287));
        httpClient = HttpClient.newHttpClient();
    }

    @Test
    void testProtocol_2026_07_28_minimal() throws Exception {
        ProtocolTestResult result = testProtocolVersion("2026-07-28", false, false);
        System.out.println("Protocol 2026-07-28 (minimal headers): " + result.outcome);
        System.out.println("  Response: " + result.responseBody);
        assertFalse(result.accepted, "Modern transport should reject initialize without MCP headers");
    }

    @Test
    void testProtocol_2026_07_28_withAccept() throws Exception {
        ProtocolTestResult result = testProtocolVersion("2026-07-28", true, false);
        System.out.println("Protocol 2026-07-28 (with Accept header): " + result.outcome);
        System.out.println("  Response: " + result.responseBody);
        assertFalse(result.accepted, "Modern transport should reject initialize even with Accept header");
    }

    @Test
    void testProtocol_2026_07_28_withBothHeaders() throws Exception {
        ProtocolTestResult result = testProtocolVersion("2026-07-28", true, true);
        System.out.println("Protocol 2026-07-28 (with Accept + MCP-Protocol-Version headers): " + result.outcome);
        System.out.println("  Response: " + result.responseBody);
        // Assert whatever the actual outcome is - this will establish the fact
        assertFalse(result.accepted, "Modern transport does not support initialize handshake");
    }

    @Test
    void testProtocol_2025_11_25() throws Exception {
        ProtocolTestResult result = testProtocolVersion("2025-11-25", true, true);
        System.out.println("Protocol 2025-11-25: " + result.outcome);
        assertFalse(result.accepted, "Older protocol versions should be rejected");
    }

    @Test
    void testProtocol_2025_06_18() throws Exception {
        ProtocolTestResult result = testProtocolVersion("2025-06-18", true, true);
        System.out.println("Protocol 2025-06-18: " + result.outcome);
        assertFalse(result.accepted, "Older protocol versions should be rejected");
    }

    @Test
    void testProtocol_2025_03_26() throws Exception {
        ProtocolTestResult result = testProtocolVersion("2025-03-26", true, true);
        System.out.println("Protocol 2025-03-26: " + result.outcome);
        assertFalse(result.accepted, "Older protocol versions should be rejected");
    }

    @Test
    void testTransportAvailability() {
        Map<String, Boolean> transports = Map.of(
            "modern.HttpServletMcpTransport", checkClassExists("io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport"),
            "streamable.HttpServletStreamableServerTransportProvider", checkClassExists("io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider"),
            "sse.HttpServletSseServerTransportProvider", checkClassExists("io.modelcontextprotocol.server.transport.HttpServletSseServerTransportProvider"),
            "stateless.HttpServletStatelessServerTransport", checkClassExists("io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport")
        );

        System.out.println("\nAvailable transports in MCP SDK 2.2.0:");
        transports.forEach((name, available) ->
            System.out.println("  " + name + ": " + (available ? "AVAILABLE" : "not found"))
        );

        assertTrue(transports.get("modern.HttpServletMcpTransport"), "Modern transport should be available");
        assertTrue(transports.get("streamable.HttpServletStreamableServerTransportProvider"),
            "Streamable transport should be available");
    }

    private boolean checkClassExists(String className) {
        try {
            Class.forName(className);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private ProtocolTestResult testProtocolVersion(String protocolVersion, boolean withAcceptHeader,
                                                   boolean withProtocolVersionHeader) throws Exception {
        String initializeRequest = """
            {
                "jsonrpc": "2.0",
                "id": 1,
                "method": "initialize",
                "params": {
                    "protocolVersion": "%s",
                    "capabilities": {},
                    "clientInfo": {
                        "name": "test-client",
                        "version": "1.0.0"
                    }
                }
            }
            """.formatted(protocolVersion);

        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + validToken);

        if (withAcceptHeader) {
            requestBuilder.header("Accept", "application/json, text/event-stream");
        }

        if (withProtocolVersionHeader) {
            requestBuilder.header("MCP-Protocol-Version", protocolVersion);
        }

        HttpRequest request = requestBuilder
            .POST(HttpRequest.BodyPublishers.ofString(initializeRequest))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        boolean accepted = response.statusCode() == 200 &&
                          !response.body().contains("\"error\"") &&
                          response.body().contains("\"result\"");

        String outcome = accepted ? "ACCEPTED" : "REJECTED";
        if (!accepted && response.body().contains("\"error\"")) {
            outcome += " (error: " + extractErrorMessage(response.body()) + ")";
        }

        return new ProtocolTestResult(protocolVersion, accepted, response.statusCode(),
                                     response.body(), outcome);
    }

    private String extractErrorMessage(String responseBody) {
        // Simple extraction - look for "message" field in error
        int messageIndex = responseBody.indexOf("\"message\"");
        if (messageIndex == -1) return "unknown";

        int colonIndex = responseBody.indexOf(":", messageIndex);
        int endIndex = responseBody.indexOf("\"", colonIndex + 2);
        if (colonIndex == -1 || endIndex == -1) return "unknown";

        String message = responseBody.substring(colonIndex + 2, endIndex);
        if (message.length() > 80) {
            message = message.substring(0, 77) + "...";
        }
        return message;
    }

    private record ProtocolTestResult(String version, boolean accepted, int statusCode,
                                     String responseBody, String outcome) {}
}
