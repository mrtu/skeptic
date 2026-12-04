package dev.joao.skeptic.ai.stream;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Simple parse test to verify basic functionality. */
class SimpleParseTest {

    @Test
    void parseSimpleTrace(@TempDir Path tempDir) throws Exception {
        Path traceFile = tempDir.resolve("test.jsonl");
        String systemInit =
                "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"test-123\",\"tools\":[\"Bash\"],\"skills\":[\"code-review\"],\"mcp_servers\":[{\"name\":\"skeptic\",\"status\":\"connected\",\"source\":\"user\"}],\"model\":\"claude-opus-5-5\",\"permissionMode\":\"dontAsk\"}";
        String result =
                "{\"type\":\"result\",\"subtype\":\"success\",\"terminal_reason\":\"completed\",\"num_turns\":1,\"total_cost_usd\":0.05,\"usage\":{\"input_tokens\":100,\"cache_creation_input_tokens\":0,\"cache_read_input_tokens\":0,\"output_tokens\":50,\"output_tokens_details\":{\"thinking_tokens\":0}},\"modelUsage\":{\"claude-opus-5-5\":{\"inputTokens\":100,\"outputTokens\":50,\"cacheReadInputTokens\":0,\"cacheCreationInputTokens\":0,\"thinkingTokens\":0,\"costUSD\":0.05}},\"permission_denials\":[]}";
        Files.writeString(traceFile, systemInit + "\n" + result + "\n");

        StreamParser parser = StreamParsers.create();
        List<StreamEvent> events = parser.parse(traceFile).toList();

        assertEquals(2, events.size());

        SystemInitEvent init = (SystemInitEvent) events.get(0);
        assertEquals("test-123", init.sessionId());
        assertEquals(List.of("code-review"), init.skills());
        assertEquals(1, init.mcpServers().size());
        assertEquals("skeptic", init.mcpServers().get(0).name());
        assertEquals("connected", init.mcpServers().get(0).status());

        ResultEvent resultEvent = (ResultEvent) events.get(1);
        assertEquals("success", resultEvent.subtype());
        assertEquals("completed", resultEvent.terminalReason());
        assertEquals(1, resultEvent.numTurns());
        assertEquals(0.05, resultEvent.totalCostUsd(), 0.001);
        assertTrue(resultEvent.permissionDenials().isEmpty());
    }
}
