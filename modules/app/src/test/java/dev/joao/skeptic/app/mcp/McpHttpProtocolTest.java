package dev.joao.skeptic.app.mcp;

import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_A;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.mcp.auth.BearerToken;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;

/** The HTTP side of {@code /mcp} once the token is valid: method, content type, size, and JSON-RPC errors. */
class McpHttpProtocolTest extends McpHttpTests {

    /** {@code skeptic.mcp.max-request-size} in {@link McpHttpTests}. */
    private static final int LIMIT = 64 * 1024;

    private BearerToken token;

    @Autowired
    McpController controller;

    @BeforeEach
    void issue() {
        token = token(SCOPE_A);
    }

    @Test
    void aToolCallAnswersInTheShapeTheCliAccepted() {
        MvcTestResult http = mvc.post()
                .uri(McpController.PATH)
                .header("Host", "127.0.0.1:7779")
                .header("Authorization", "Bearer " + token.value())
                .header("Accept", "application/json, text/event-stream")
                .header("Mcp-Method", "tools/call")
                .header("Mcp-Name", "github_pr")
                .header("MCP-Protocol-Version", "2026-07-28")
                .contentType(MediaType.APPLICATION_JSON)
                .content(toolsCall("github_pr", args()))
                .exchange();

        assertThat(http.getResponse().getStatus()).isEqualTo(200);
        assertThat(http.getResponse().getContentType()).startsWith("application/json");
        assertThat(http.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
        JsonNode response = json(http);
        assertThat(response.get("id").asInt()).isEqualTo(7);
        JsonNode result = response.get("result");
        assertThat(result.get("isError").asBoolean()).isFalse();
        assertThat(result.get("resultType").asString()).isEqualTo("complete");
        assertThat(result.at("/content/0/type").asString()).isEqualTo("text");
        assertThat(JSON.readTree(result.at("/content/0/text").asString())).isEqualTo(result.get("structuredContent"));
        assertThat(result.at("/structuredContent/number").asInt()).isEqualTo(1);
    }

    @Test
    void aToolErrorIsAResultTheAgentCanRead() {
        JsonNode result = callResult(post(
                token, toolsCall("source", args().put("path", "../etc/passwd").put("side", "HEAD"))));

        assertThat(result.get("isError").asBoolean()).isTrue();
        assertThat(result.has("structuredContent")).isFalse();
        JsonNode error = JSON.readTree(result.at("/content/0/text").asString()).get("error");
        assertThat(error.get("code").asString()).isNotBlank();
        assertThat(error.get("message").asString()).isNotBlank();
    }

    @Test
    void invalidArgumentsAreAToolErrorNotAProtocolError() {
        JsonNode result = callResult(post(token, toolsCall("source", args().put("side", "HEAD"))));

        assertThat(result.get("isError").asBoolean()).isTrue();
        assertThat(result.at("/content/0/text").asString()).contains("invalid_input");
    }

    @Test
    void onlyPostIsAllowed() {
        for (var request : java.util.List.of(mvc.get(), mvc.put(), mvc.delete())) {
            MvcTestResult result = request.uri(McpController.PATH)
                    .header("Host", "127.0.0.1:7779")
                    .header("Authorization", "Bearer " + token.value())
                    .exchange();
            assertThat(result.getResponse().getStatus()).isEqualTo(405);
            assertThat(result.getResponse().getHeader("Allow")).isEqualTo("POST");
        }
    }

    @Test
    void theBodyMustBeJson() {
        for (String type : new String[] {
            "text/plain", "application/x-www-form-urlencoded", "multipart/form-data", "application/jsonx", "garbage"
        }) {
            MvcTestResult result = mvc.post()
                    .uri(McpController.PATH)
                    .header("Host", "127.0.0.1:7779")
                    .header("Authorization", "Bearer " + token.value())
                    .header("Content-Type", type)
                    .content(toolsList())
                    .exchange();
            assertThat(result.getResponse().getStatus()).as(type).isEqualTo(415);
        }
        MvcTestResult withCharset = mvc.post()
                .uri(McpController.PATH)
                .header("Host", "127.0.0.1:7779")
                .header("Authorization", "Bearer " + token.value())
                .header("Content-Type", "application/json; charset=utf-8")
                .content(toolsList())
                .exchange();
        assertThat(withCharset.getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void aBodyOverTheLimitIsRefusedUnparsed() {
        String padded = paddedToolsList(LIMIT + 1);
        String fits = paddedToolsList(LIMIT);

        assertThat(post(token, padded).getResponse().getStatus()).isEqualTo(413);
        assertThat(post(token, fits).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void aDeclaredLengthOverTheLimitIsRefusedBeforeReading() throws Exception {
        // MockMvc derives Content-Length from the content, so call the controller with a request that declares more
        MockHttpServletRequest request = new MockHttpServletRequest("POST", McpController.PATH) {
            @Override
            public long getContentLengthLong() {
                return LIMIT + 1L;
            }

            @Override
            public jakarta.servlet.ServletInputStream getInputStream() {
                throw new AssertionError("the body was read");
            }
        };
        request.addHeader("Authorization", "Bearer " + token.value());
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        MockHttpServletResponse response = new MockHttpServletResponse();

        controller.handle(request, response);

        assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    void protocolErrorsUseJsonRpcCodes() {
        assertError(post(token, "{broken"), 400, McpProtocol.PARSE_ERROR);
        assertError(post(token, ""), 400, McpProtocol.PARSE_ERROR);
        assertError(
                post(token, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"} trailing"),
                400,
                McpProtocol.PARSE_ERROR);
        assertError(
                post(token, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"method\":\"ping\"}"),
                400,
                McpProtocol.PARSE_ERROR);
        assertError(post(token, "[" + toolsList() + "]"), 400, McpProtocol.INVALID_REQUEST);
        assertError(post(token, "42"), 400, McpProtocol.INVALID_REQUEST);
        assertError(post(token, "{\"id\":1,\"method\":\"tools/list\"}"), 400, McpProtocol.INVALID_REQUEST);
        assertError(
                post(token, "{\"jsonrpc\":\"2.0\",\"id\":{},\"method\":\"tools/list\"}"),
                400,
                McpProtocol.INVALID_REQUEST);
        assertError(
                post(token, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":[]}"),
                400,
                McpProtocol.INVALID_PARAMS);
        assertError(post(token, request(1, "resources/list", args())), 404, McpProtocol.METHOD_NOT_FOUND);
        assertError(post(token, request(1, "initialize", args())), 400, McpProtocol.HANDSHAKE_UNSUPPORTED);
        assertError(post(token, toolsCall("no_such_tool", args())), 400, McpProtocol.INVALID_PARAMS);
        assertError(post(token, toolsCall("overlay_finding", args())), 400, McpProtocol.INVALID_PARAMS);
        assertError(post(token, request(1, "tools/call", args())), 400, McpProtocol.INVALID_PARAMS);
        assertError(
                post(
                        token,
                        request(1, "tools/call", args().put("name", "github_pr").put("arguments", "x"))),
                400,
                McpProtocol.INVALID_PARAMS);
    }

    @Test
    void headersMustAgreeWithTheBody() {
        MvcTestResult method = mvc.post()
                .uri(McpController.PATH)
                .header("Host", "127.0.0.1:7779")
                .header("Authorization", "Bearer " + token.value())
                .header("Mcp-Method", "tools/list")
                .contentType(MediaType.APPLICATION_JSON)
                .content(toolsCall("github_pr", args()))
                .exchange();
        MvcTestResult name = mvc.post()
                .uri(McpController.PATH)
                .header("Host", "127.0.0.1:7779")
                .header("Authorization", "Bearer " + token.value())
                .header("Mcp-Method", "tools/call")
                .header("Mcp-Name", "github_checks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(toolsCall("github_pr", args()))
                .exchange();

        assertError(method, 400, McpProtocol.INVALID_REQUEST);
        assertError(name, 400, McpProtocol.INVALID_REQUEST);
    }

    @Test
    void notificationsAreAcceptedWithoutABody() {
        MvcTestResult result =
                post(token, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\",\"params\":{}}");

        assertThat(result.getResponse().getStatus()).isEqualTo(202);
        assertThat(result.getResponse().getContentAsByteArray()).isEmpty();
    }

    @Test
    void pingAnswersEmpty() {
        JsonNode response = json(post(token, request("p", "ping", args())));

        assertThat(response.get("id").asString()).isEqualTo("p");
        assertThat(response.has("result")).isTrue();
    }

    @Test
    void errorsNeverEchoTheRequest() {
        String marker = "MARKER-" + "x".repeat(20);

        assertThat(text(post(token, toolsCall(marker, args())))).doesNotContain(marker);
        assertThat(text(post(token, request(1, marker, args())))).doesNotContain(marker);
        assertThat(text(post(token, "{\"" + marker + "\""))).doesNotContain(marker);
    }

    private static String paddedToolsList(int size) {
        String base = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{\"pad\":\"\"}}";
        int padding = size - base.length();
        return base.replace("\"pad\":\"\"", "\"pad\":\"" + "x".repeat(padding) + "\"");
    }

    private static void assertError(MvcTestResult result, int status, int code) {
        assertThat(result.getResponse().getStatus()).isEqualTo(status);
        JsonNode response = json(result);
        assertThat(response.has("result")).isFalse();
        assertThat(response.at("/error/code").asInt()).isEqualTo(code);
        assertThat(response.at("/error/message").asString()).isNotBlank();
    }
}
