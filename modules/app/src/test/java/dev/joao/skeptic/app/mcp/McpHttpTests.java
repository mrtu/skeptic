package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The app with fake ports, and helpers that talk to {@code /mcp} as claude CLI 2.1.322 does (S3b). */
@SpringBootTest(properties = {"skeptic.mcp.max-request-size=64KB"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(McpTestBeans.class)
abstract class McpHttpTests {

    static final ObjectMapper JSON = JsonMapper.builder().build();

    @Autowired
    MockMvcTester mvc;

    @Autowired
    TokenIssuer issuer;

    @Autowired
    MutableClock clock;

    BearerToken token(ReviewScope scope) {
        return issuer.issue(scope, Duration.ofHours(1));
    }

    /** A JSON-RPC request with the CLI's {@code _meta}. */
    static String request(Object id, String method, ObjectNode params) {
        ObjectNode meta = params.putObject("_meta");
        meta.put("io.modelcontextprotocol/protocolVersion", McpProtocol.PROTOCOL_VERSION);
        meta.putObject("io.modelcontextprotocol/clientInfo")
                .put("name", "claude-code")
                .put("version", "2.1.322");
        ObjectNode request = JSON.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.set("id", JSON.valueToTree(id));
        request.put("method", method);
        request.set("params", params);
        return JSON.writeValueAsString(request);
    }

    static String toolsList() {
        return request(1, "tools/list", JSON.createObjectNode());
    }

    static String toolsCall(String tool, ObjectNode arguments) {
        ObjectNode params = JSON.createObjectNode();
        params.put("name", tool);
        params.set("arguments", arguments);
        return request(7, "tools/call", params);
    }

    static ObjectNode args() {
        return JSON.createObjectNode();
    }

    /** POSTs {@code body} from loopback with the given {@code Authorization} header. */
    MvcTestResult post(String authorization, String body) {
        return mvc.post()
                .uri(McpController.PATH)
                .header("Host", "127.0.0.1:7779")
                .header("Authorization", authorization)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    MvcTestResult post(BearerToken token, String body) {
        return post("Bearer " + token.value(), body);
    }

    static JsonNode json(MvcTestResult result) {
        return JSON.readTree(text(result));
    }

    static String text(MvcTestResult result) {
        return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    /** The {@code result} of a {@code tools/call}, failing when the call was a protocol error. */
    static JsonNode callResult(MvcTestResult result) {
        JsonNode body = json(result);
        if (!body.has("result")) {
            throw new AssertionError("not a result: " + body);
        }
        return body.get("result");
    }
}
