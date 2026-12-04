package dev.joao.skeptic.spike.s3;

import dev.joao.skeptic.spike.s3.auth.JobContext;
import dev.joao.skeptic.spike.s3.auth.TokenStore;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.ListToolsResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests using the MCP SDK client.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class McpSdkClientTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TokenStore tokenStore;

    private McpSyncClient mcpClient;
    private String validToken;

    @BeforeEach
    void setUp() {
        validToken = "test-token-" + System.currentTimeMillis();
        tokenStore.register(validToken, new JobContext("job-123", 18287));

        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://127.0.0.1:" + port + "/mcp")
            .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                (req, headers, ctx) -> headers.add("Authorization", "Bearer " + validToken)
            ))
            .build();

        mcpClient = McpClient.sync(transport).build();
    }

    @Test
    void testToolsList() {
        ListToolsResult result = mcpClient.tools().list();

        assertNotNull(result);
        assertNotNull(result.tools());
        assertEquals(2, result.tools().size());

        // Check tool names
        boolean hasSource = false;
        boolean hasSubmitHint = false;

        for (Tool tool : result.tools()) {
            if ("source".equals(tool.name())) {
                hasSource = true;
                assertNotNull(tool.inputSchema());
                assertNotNull(tool.description());
            } else if ("submit_hint".equals(tool.name())) {
                hasSubmitHint = true;
                assertNotNull(tool.inputSchema());
            }
        }

        assertTrue(hasSource, "source tool should be listed");
        assertTrue(hasSubmitHint, "submit_hint tool should be listed");
    }

    @Test
    void testCallSourceTool() {
        CallToolResult result = mcpClient.tool("source")
            .arguments(Map.of(
                "path", "src/Example.java",
                "from", 10,
                "to", 20
            ))
            .call();

        assertNotNull(result);
        assertNotNull(result.content());
        assertFalse(result.content().isEmpty());

        TextContent textContent = (TextContent) result.content().get(0);
        String text = textContent.text();
        assertNotNull(text);
        assertTrue(text.contains("job-123"), "Response should include job ID");
        assertTrue(text.contains("18287"), "Response should include PR number");
    }

    @Test
    void testCallSubmitHintTool() {
        CallToolResult result = mcpClient.tool("submit_hint")
            .arguments(Map.of(
                "kind", "intent",
                "text", "This is a test hint"
            ))
            .call();

        assertNotNull(result);
        assertNotNull(result.content());
        assertFalse(result.content().isEmpty());

        TextContent textContent = (TextContent) result.content().get(0);
        String text = textContent.text();
        assertTrue(text.contains("submitted successfully"));
        assertTrue(text.contains("job-123"));
    }

    @Test
    void testSourceToolValidation() {
        CallToolResult result = mcpClient.tool("source")
            .arguments(Map.of(
                "path", "test.java",
                "from", 20,
                "to", 10  // Invalid - from > to
            ))
            .call();

        assertNotNull(result);
        assertTrue(result.isError(), "Should return error for invalid range");

        TextContent textContent = (TextContent) result.content().get(0);
        String error = textContent.text();
        assertTrue(error.contains("from must be <= to"));
    }

    @Test
    void testSubmitHintValidation() {
        CallToolResult result = mcpClient.tool("submit_hint")
            .arguments(Map.of(
                "kind", "invalid-kind",
                "text", "Some text"
            ))
            .call();

        assertNotNull(result);
        assertTrue(result.isError(), "Should return error for invalid kind");

        TextContent textContent = (TextContent) result.content().get(0);
        String error = textContent.text();
        assertTrue(error.contains("invalid-kind"));
    }

    @Test
    void testSubmitHintTextLengthValidation() {
        String longText = "x".repeat(1001);

        CallToolResult result = mcpClient.tool("submit_hint")
            .arguments(Map.of(
                "kind", "intent",
                "text", longText
            ))
            .call();

        assertNotNull(result);
        assertTrue(result.isError(), "Should return error for text too long");

        TextContent textContent = (TextContent) result.content().get(0);
        String error = textContent.text();
        assertTrue(error.contains("1000 characters"));
    }

    @Test
    void testMissingToken() {
        // Create client without auth header
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://127.0.0.1:" + port + "/mcp")
            .build();

        McpSyncClient client = McpClient.sync(transport).build();
        assertThrows(Exception.class, () -> client.tools().list(), "Should fail without token");
    }

    @Test
    void testInvalidToken() {
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://127.0.0.1:" + port + "/mcp")
            .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                (req, headers, ctx) -> headers.add("Authorization", "Bearer invalid-token")
            ))
            .build();

        McpSyncClient client = McpClient.sync(transport).build();
        assertThrows(Exception.class, () -> client.tools().list(), "Should fail with invalid token");
    }

    @Test
    void testTokenRevocation() {
        // First request should succeed
        ListToolsResult result1 = mcpClient.tools().list();
        assertNotNull(result1);

        // Revoke the token
        tokenStore.revoke(validToken);

        // Second request should fail
        assertThrows(Exception.class, () -> mcpClient.tools().list(), "Should fail after token revocation");
    }
}
