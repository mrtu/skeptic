package dev.joao.skeptic.mcp.read;

import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.mcp.internal.read.handlers.LinearIssueHandler;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Tests for {@link LinearIssueHandler}. */
class LinearIssueHandlerTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private ReviewScope scope() {
        return new ReviewScope(
                JobId.of("01JDTEST00000000000000000A"),
                PrNumber.of(100),
                CommitSha.of("0000000000000000000000000000000000000002"),
                CommitSha.of("0000000000000000000000000000000000000001"),
                Set.of());
    }

    @Test
    void returnsNotAvailableError() {
        LinearIssueHandler handler = new LinearIssueHandler(mapper);
        JsonNode args = mapper.createObjectNode().put("id", "OA-123");
        ToolResult result = handler.execute(scope(), args);

        assertFalse(result.isSuccess());
        assertEquals("not_available", result.error().get().code());
        assertTrue(result.error().get().message().contains("not yet available"));
    }
}
