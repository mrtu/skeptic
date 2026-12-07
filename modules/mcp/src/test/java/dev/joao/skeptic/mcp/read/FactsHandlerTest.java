package dev.joao.skeptic.mcp.read;

import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.mcp.internal.read.handlers.FactsHandler;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Tests for {@link FactsHandler}. */
class FactsHandlerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final InMemoryFactsStore factsStore = new InMemoryFactsStore();
    private final MutableClock clock = new MutableClock();

    private ReviewScope scope(int pr, String head) {
        return new ReviewScope(
                JobId.of("01JDTEST00000000000000000A"),
                PrNumber.of(pr),
                CommitSha.of("0000000000000000000000000000000000000001"),
                CommitSha.of(head),
                Set.of());
    }

    @Test
    void returnsAllFacts() {
        CommitSha head = CommitSha.of("0000000000000000000000000000000000000002");
        CommitSha mergeBase = CommitSha.of("0000000000000000000000000000000000000001");
        Instant now = clock.instant();

        Fact fact1 = new Fact("F1", FactKind.SIZE, FactSource.GIT, head, "10 files changed", null);
        Fact fact2 = new Fact("F2", FactKind.CI_CHECK, FactSource.SNAPSHOT, head, "2 checks failing", null);

        FactsPack pack = new FactsPack(PrNumber.of(100), head, mergeBase, now, List.of(fact1, fact2));
        factsStore.save(pack);

        FactsHandler handler = new FactsHandler(factsStore, mapper);
        ToolResult result = handler.execute(scope(100, head.hex()), mapper.createObjectNode());

        assertTrue(result.isSuccess());
        JsonNode data = result.data().get();
        assertEquals(100, data.get("pr").asInt());
        assertEquals(head.hex(), data.get("head").asString());
        assertEquals(mergeBase.hex(), data.get("mergeBase").asString());

        JsonNode facts = data.get("facts");
        assertEquals(2, facts.size());
        assertEquals("F1", facts.get(0).get("id").asString());
        assertEquals("size", facts.get(0).get("kind").asString());
        assertEquals("GIT", facts.get(0).get("source").asString());
        assertEquals("10 files changed", facts.get(0).get("title").asString());
    }

    @Test
    void filtersFactsByKind() {
        CommitSha head = CommitSha.of("0000000000000000000000000000000000000003");
        CommitSha mergeBase = CommitSha.of("0000000000000000000000000000000000000001");

        Fact sizeF = new Fact("F1", FactKind.SIZE, FactSource.GIT, head, "Size fact", null);
        Fact ciF = new Fact("F2", FactKind.CI_CHECK, FactSource.SNAPSHOT, head, "CI fact", null);
        Fact threadsF = new Fact("F3", FactKind.THREADS, FactSource.SNAPSHOT, head, "Threads fact", null);

        FactsPack pack =
                new FactsPack(PrNumber.of(200), head, mergeBase, clock.instant(), List.of(sizeF, ciF, threadsF));
        factsStore.save(pack);

        FactsHandler handler = new FactsHandler(factsStore, mapper);
        JsonNode args = mapper.createObjectNode().put("kind", "ci-check");
        ToolResult result = handler.execute(scope(200, head.hex()), args);

        assertTrue(result.isSuccess());
        JsonNode facts = result.data().get().get("facts");
        assertEquals(1, facts.size());
        assertEquals("F2", facts.get(0).get("id").asString());
        assertEquals("ci-check", facts.get(0).get("kind").asString());
    }

    @Test
    void returnsErrorWhenPackNotFound() {
        FactsHandler handler = new FactsHandler(factsStore, mapper);
        ToolResult result =
                handler.execute(scope(999, "0000000000000000000000000000000000000099"), mapper.createObjectNode());

        assertFalse(result.isSuccess());
        assertEquals("not_found", result.error().get().code());
        assertTrue(result.error().get().message().contains("No facts pack for PR 999"));
    }

    @Test
    void handlesFactsWithJsonPayload() {
        CommitSha head = CommitSha.of("0000000000000000000000000000000000000004");
        CommitSha mergeBase = CommitSha.of("0000000000000000000000000000000000000001");

        String payload = "{\"added\": 100, \"deleted\": 50}";
        Fact fact = new Fact("F1", FactKind.SIZE, FactSource.GIT, head, "Size fact", payload);

        FactsPack pack = new FactsPack(PrNumber.of(300), head, mergeBase, clock.instant(), List.of(fact));
        factsStore.save(pack);

        FactsHandler handler = new FactsHandler(factsStore, mapper);
        ToolResult result = handler.execute(scope(300, head.hex()), mapper.createObjectNode());

        assertTrue(result.isSuccess());
        JsonNode factNode = result.data().get().get("facts").get(0);
        JsonNode payloadNode = factNode.get("payload");
        assertNotNull(payloadNode);
        assertEquals(100, payloadNode.get("added").asInt());
        assertEquals(50, payloadNode.get("deleted").asInt());
    }
}
