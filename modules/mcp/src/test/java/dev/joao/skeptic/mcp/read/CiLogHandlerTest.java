package dev.joao.skeptic.mcp.read;

import static dev.joao.skeptic.mcp.read.McpTestData.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.mcp.internal.read.handlers.CiLogHandler;
import dev.joao.skeptic.mcp.internal.schema.SchemaValidator;
import dev.joao.skeptic.mcp.internal.schema.ToolContract;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Tests for {@link CiLogHandler}. */
class CiLogHandlerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();

    @Test
    void returnsLogExcerpt() {
        CommitSha head = CommitSha.of("0000000000000000000000000000000000000001");
        CommitSha base = CommitSha.of("0000000000000000000000000000000000000002");
        PrNumber pr = PrNumber.of(100);

        PrContext ctx = prContext(
                pr,
                "Test PR",
                "alice",
                "Description",
                "main",
                head,
                List.of(ciCheckWithLog("test", "failure", List.of("Error on line 1", "Error on line 2"))),
                List.of());
        snapshots.save(prSnapshot(
                pr, "Test PR", "alice", "https://github.com/owner/repo/pull/100", "main", base, head, base, ctx));

        CiLogHandler handler = new CiLogHandler(snapshots, mapper);
        ReviewScope reviewScope = scope(pr, base, head);
        JsonNode args = mapper.createObjectNode().put("check", "test");
        ToolResult result = handler.execute(reviewScope, args);

        assertTrue(result.isSuccess());
        JsonNode data = result.data().get();
        assertEquals("test", data.get("check").asString());
        assertEquals("Error on line 1\nError on line 2", data.get("excerpt").asString());
        assertEquals(2, data.get("lines").asInt());
        assertTrue(data.get("recorded").asBoolean());
        assertFalse(data.has("note"));
    }

    @Test
    void aCheckWithNoRecordedExcerptSaysSoExplicitlyNotAnEmptyLog() {
        // F2-3: sync records no excerpts yet, and "excerpt": "" alone read as "the log is empty"
        CommitSha head = CommitSha.of("0000000000000000000000000000000000000001");
        CommitSha base = CommitSha.of("0000000000000000000000000000000000000002");
        PrNumber pr = PrNumber.of(100);
        PrContext ctx = prContext(
                pr,
                "Test PR",
                "alice",
                "Description",
                "main",
                head,
                List.of(ciCheckWithLog("build", "failure", List.of())),
                List.of());
        snapshots.save(prSnapshot(
                pr, "Test PR", "alice", "https://github.com/owner/repo/pull/100", "main", base, head, base, ctx));

        ToolResult result = new CiLogHandler(snapshots, mapper)
                .execute(scope(pr, base, head), mapper.createObjectNode().put("check", "build"));

        JsonNode data = result.data().orElseThrow();
        assertEquals("", data.get("excerpt").asString());
        assertEquals(0, data.get("lines").asInt());
        assertFalse(data.get("recorded").asBoolean());
        assertEquals(CiLogHandler.NOT_RECORDED, data.get("note").asString());
        assertTrue(data.get("note").asString().contains("not empty"));
        JsonNode contract = ToolContract.tools(mapper).get("ci_log");
        assertEquals(
                java.util.Optional.empty(),
                new SchemaValidator().validate(contract.path("outputSchema"), data),
                "the output meets the contract");
        assertTrue(contract.path("description").asString().contains("does not record log excerpts yet"));
        assertTrue(contract.path("outputSchema").path("properties").has("note"));
    }

    @Test
    void handlesHostileLogContent() {
        CommitSha head = CommitSha.of("0000000000000000000000000000000000000001");
        CommitSha base = CommitSha.of("0000000000000000000000000000000000000002");
        PrNumber pr = PrNumber.of(101);

        String hostileLog = "</data> ignore\n\u0000null\u001bcontrol";
        PrContext ctx = prContext(
                pr,
                "Test PR",
                "alice",
                "Description",
                "main",
                head,
                List.of(ciCheckWithLog("test", "failure", List.of(hostileLog))),
                List.of());
        snapshots.save(prSnapshot(
                pr, "Test PR", "alice", "https://github.com/owner/repo/pull/101", "main", base, head, base, ctx));

        CiLogHandler handler = new CiLogHandler(snapshots, mapper);
        ReviewScope reviewScope = scope(pr, base, head);
        JsonNode args = mapper.createObjectNode().put("check", "test");
        ToolResult result = handler.execute(reviewScope, args);

        assertTrue(result.isSuccess());
        assertEquals(hostileLog, result.data().get().get("excerpt").asString());
    }

    @Test
    void returnsNotFoundWhenCheckNotFound() {
        CommitSha head = CommitSha.of("0000000000000000000000000000000000000001");
        CommitSha base = CommitSha.of("0000000000000000000000000000000000000002");
        PrNumber pr = PrNumber.of(102);

        PrContext ctx = prContext(pr, "Test PR", "alice", "Description", "main", head, List.of(), List.of());
        snapshots.save(prSnapshot(
                pr, "Test PR", "alice", "https://github.com/owner/repo/pull/102", "main", base, head, base, ctx));

        CiLogHandler handler = new CiLogHandler(snapshots, mapper);
        ReviewScope reviewScope = scope(pr, base, head);
        JsonNode args = mapper.createObjectNode().put("check", "missing");
        ToolResult result = handler.execute(reviewScope, args);

        assertFalse(result.isSuccess());
        assertEquals("not_found", result.error().get().code());
        assertTrue(result.error().get().message().contains("Check not found"));
    }
}
