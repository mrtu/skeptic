package dev.joao.skeptic.spike.s3;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
 * Integration tests for the MCP HTTP server using Java HttpClient.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class McpHttpServerTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TokenStore tokenStore;

    private HttpClient httpClient;
    private ObjectMapper objectMapper;
    private String baseUrl;
    private String validToken;

    @BeforeEach
    void setUp() {
        httpClient = HttpClient.newHttpClient();
        objectMapper = new ObjectMapper();
        baseUrl = "http://127.0.0.1:" + port;

        // Register a test token
        validToken = "test-token-" + System.currentTimeMillis();
        tokenStore.register(validToken, new JobContext("job-123", 18287));
    }

    @Test
    void testInitializeConnection() throws Exception {
        Map<String, Object> request = Map.of(
            "jsonrpc", "2.0",
            "id", 1,
            "method", "initialize",
            "params", Map.of(
                "protocolVersion", "2026-07-28",
                "capabilities", Map.of(),
                "clientInfo", Map.of("name", "test-client", "version", "1.0.0")
            )
        );

        HttpResponse<String> response = sendMcpRequest(request, validToken);

        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertTrue(body.has("result"));
        assertEquals("skeptic-s3-spike", body.path("result").path("serverInfo").path("name").asText());
    }

    @Test
    void testToolsList() throws Exception {
        Map<String, Object> request = Map.of(
            "jsonrpc", "2.0",
            "id", 2,
            "method", "tools/list",
            "params", Map.of()
        );

        HttpResponse<String> response = sendMcpRequest(request, validToken);

        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertTrue(body.has("result"));

        JsonNode tools = body.path("result").path("tools");
        assertTrue(tools.isArray());
        assertEquals(2, tools.size());

        // Check tool names
        boolean hasSource = false;
        boolean hasSubmitHint = false;
        for (JsonNode tool : tools) {
            String name = tool.path("name").asText();
            if ("source".equals(name)) {
                hasSource = true;
                // Check input schema
                JsonNode schema = tool.path("inputSchema");
                assertTrue(schema.has("properties"));
                assertTrue(schema.path("properties").has("path"));
                assertTrue(schema.path("required").isArray());
            } else if ("submit_hint".equals(name)) {
                hasSubmitHint = true;
                JsonNode schema = tool.path("inputSchema");
                assertTrue(schema.path("properties").has("kind"));
                assertTrue(schema.path("properties").has("text"));
            }
        }
        assertTrue(hasSource, "source tool should be listed");
        assertTrue(hasSubmitHint, "submit_hint tool should be listed");
    }

    @Test
    void testCallSourceTool() throws Exception {
        Map<String, Object> request = Map.of(
            "jsonrpc", "2.0",
            "id", 3,
            "method", "tools/call",
            "params", Map.of(
                "name", "source",
                "arguments", Map.of(
                    "path", "src/Example.java",
                    "from", 10,
                    "to", 20
                )
            )
        );

        HttpResponse<String> response = sendMcpRequest(request, validToken);

        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertTrue(body.has("result"));

        JsonNode content = body.path("result").path("content");
        assertTrue(content.isArray());
        assertTrue(content.size() > 0);

        String text = content.get(0).path("text").asText();
        assertTrue(text.contains("job-123"), "Response should include job ID");
        assertTrue(text.contains("18287"), "Response should include PR number");
    }

    @Test
    void testCallSubmitHintTool() throws Exception {
        Map<String, Object> request = Map.of(
            "jsonrpc", "2.0",
            "id", 4,
            "method", "tools/call",
            "params", Map.of(
                "name", "submit_hint",
                "arguments", Map.of(
                    "kind", "intent",
                    "text", "This is a test hint about the code's intent"
                )
            )
        );

        HttpResponse<String> response = sendMcpRequest(request, validToken);

        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertTrue(body.has("result"));

        JsonNode content = body.path("result").path("content");
        assertTrue(content.isArray());

        String text = content.get(0).path("text").asText();
        assertTrue(text.contains("submitted successfully"));
        assertTrue(text.contains("job-123"));
    }

    @Test
    void testValidationError() throws Exception {
        Map<String, Object> request = Map.of(
            "jsonrpc", "2.0",
            "id", 5,
            "method", "tools/call",
            "params", Map.of(
                "name", "submit_hint",
                "arguments", Map.of(
                    "kind", "invalid-kind",
                    "text", "Some text"
                )
            )
        );

        HttpResponse<String> response = sendMcpRequest(request, validToken);

        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());

        // Validation errors are returned as error outcomes in the result
        assertTrue(body.has("result"));
        JsonNode result = body.path("result");
        assertTrue(result.path("isError").asBoolean());

        String error = result.path("content").get(0).path("text").asText();
        assertTrue(error.contains("invalid-kind"));
    }

    @Test
    void testMissingToken() throws Exception {
        Map<String, Object> request = Map.of(
            "jsonrpc", "2.0",
            "id", 6,
            "method", "tools/list",
            "params", Map.of()
        );

        HttpRequest httpRequest = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + "/mcp"))
            .header("Content-Type", "application/json")
            // No Authorization header
            .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(request)))
            .build();

        HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());

        assertEquals(401, response.statusCode());
    }

    @Test
    void testInvalidToken() throws Exception {
        Map<String, Object> request = Map.of(
            "jsonrpc", "2.0",
            "id", 7,
            "method", "tools/list",
            "params", Map.of()
        );

        HttpResponse<String> response = sendMcpRequest(request, "invalid-token-xyz");

        assertEquals(401, response.statusCode());
    }

    @Test
    void testTokenRevocation() throws Exception {
        // First request should succeed
        Map<String, Object> request = Map.of(
            "jsonrpc", "2.0",
            "id", 8,
            "method", "tools/list",
            "params", Map.of()
        );

        HttpResponse<String> response1 = sendMcpRequest(request, validToken);
        assertEquals(200, response1.statusCode());

        // Revoke the token
        tokenStore.revoke(validToken);

        // Second request should fail
        HttpResponse<String> response2 = sendMcpRequest(request, validToken);
        assertEquals(401, response2.statusCode());
    }

    @Test
    void testSourceToolValidation() throws Exception {
        // Test invalid line range
        Map<String, Object> request = Map.of(
            "jsonrpc", "2.0",
            "id", 9,
            "method", "tools/call",
            "params", Map.of(
                "name", "source",
                "arguments", Map.of(
                    "path", "test.java",
                    "from", 20,
                    "to", 10  // Invalid - from > to
                )
            )
        );

        HttpResponse<String> response = sendMcpRequest(request, validToken);

        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertTrue(body.path("result").path("isError").asBoolean());

        String error = body.path("result").path("content").get(0).path("text").asText();
        assertTrue(error.contains("from must be <= to"));
    }

    @Test
    void testSubmitHintTextLengthValidation() throws Exception {
        // Create text longer than 1000 characters
        String longText = "x".repeat(1001);

        Map<String, Object> request = Map.of(
            "jsonrpc", "2.0",
            "id", 10,
            "method", "tools/call",
            "params", Map.of(
                "name", "submit_hint",
                "arguments", Map.of(
                    "kind", "intent",
                    "text", longText
                )
            )
        );

        HttpResponse<String> response = sendMcpRequest(request, validToken);

        assertEquals(200, response.statusCode());
        JsonNode body = objectMapper.readTree(response.body());
        assertTrue(body.path("result").path("isError").asBoolean());

        String error = body.path("result").path("content").get(0).path("text").asText();
        assertTrue(error.contains("1000 characters"));
    }

    private HttpResponse<String> sendMcpRequest(Map<String, Object> request, String token) throws Exception {
        HttpRequest httpRequest = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + token)
            .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(request)))
            .build();

        return httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
    }
}
