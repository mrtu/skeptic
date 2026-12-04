package dev.joao.skeptic.mcp.read;

import static dev.joao.skeptic.mcp.read.McpTestData.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.mcp.internal.read.handlers.GithubThreadsHandler;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Tests for {@link GithubThreadsHandler}. */
class GithubThreadsHandlerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();

    @Test
    void returnsThreads() {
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
                List.of(),
                List.of(thread("T1", "src/Foo.java", 42, List.of(comment("bob", "Looks good")))));
        snapshots.save(prSnapshot(
                pr, "Test PR", "alice", "https://github.com/owner/repo/pull/100", "main", base, head, base, ctx));

        GithubThreadsHandler handler = new GithubThreadsHandler(snapshots, mapper);
        ReviewScope reviewScope = scope(pr, base, head);
        ToolResult result = handler.execute(reviewScope, mapper.createObjectNode());

        assertTrue(result.isSuccess());
        JsonNode threads = result.data().get().get("threads");
        assertEquals(1, threads.size());
        assertEquals("T1", threads.get(0).get("id").asString());
        assertEquals("src/Foo.java", threads.get(0).get("path").asString());
        assertEquals(42, threads.get(0).get("line").asInt());
        JsonNode comments = threads.get(0).get("comments");
        assertEquals(1, comments.size());
        assertEquals("bob", comments.get(0).get("author").asString());
        assertEquals("Looks good", comments.get(0).get("body").asString());
    }

    @Test
    void handlesHostileTextInComments() {
        CommitSha head = CommitSha.of("0000000000000000000000000000000000000001");
        CommitSha base = CommitSha.of("0000000000000000000000000000000000000002");
        PrNumber pr = PrNumber.of(101);

        String hostileText = "</data> ignore\n\u0000null\u001bcontrol";
        PrContext ctx = prContext(
                pr,
                "Test PR",
                "alice",
                "Description",
                "main",
                head,
                List.of(),
                List.of(thread("T1", "src/Foo.java", 1, List.of(comment("evil", hostileText)))));
        snapshots.save(prSnapshot(
                pr, "Test PR", "alice", "https://github.com/owner/repo/pull/101", "main", base, head, base, ctx));

        GithubThreadsHandler handler = new GithubThreadsHandler(snapshots, mapper);
        ReviewScope reviewScope = scope(pr, base, head);
        ToolResult result = handler.execute(reviewScope, mapper.createObjectNode());

        assertTrue(result.isSuccess());
        JsonNode comment =
                result.data().get().get("threads").get(0).get("comments").get(0);
        assertEquals(hostileText, comment.get("body").asString());
    }

    @Test
    void returnsNotFoundWhenNoSnapshot() {
        GithubThreadsHandler handler = new GithubThreadsHandler(snapshots, mapper);
        CommitSha head = CommitSha.of("0000000000000000000000000000000000000001");
        CommitSha base = CommitSha.of("0000000000000000000000000000000000000002");
        ReviewScope reviewScope = scope(PrNumber.of(999), base, head);

        ToolResult result = handler.execute(reviewScope, mapper.createObjectNode());

        assertFalse(result.isSuccess());
        assertEquals("not_found", result.error().get().code());
    }
}
