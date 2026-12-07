package dev.joao.skeptic.mcp.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.mcp.internal.read.OutputBudget;
import dev.joao.skeptic.mcp.internal.schema.SchemaValidator;
import dev.joao.skeptic.mcp.internal.schema.ToolContract;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** One byte budget for every tool's output, with long lines cut (wave 2a review, MCP-1 M3). */
class OutputBudgetTest {
    private static final int BUDGET = ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES;
    private static final PrNumber PR = PrNumber.of(7);

    private final ObjectMapper mapper = new ObjectMapper();
    private final SchemaValidator validator = new SchemaValidator();
    private final Map<String, JsonNode> contract = ToolContract.tools(mapper);

    // --- OutputBudget on its own

    @Test
    void outputWithinTheBudgetIsReturnedUnchanged() {
        ObjectNode out = mapper.createObjectNode().put("text", "short").put("truncated", false);

        assertThat(OutputBudget.DEFAULT.fit(out)).isEqualTo(out);
    }

    @Test
    void aLineOverTheLimitIsCutWithAMarkerAndOtherLinesStay() {
        OutputBudget budget = new OutputBudget(OutputBudget.MIN_BYTES * 4, 100);
        ObjectNode out = mapper.createObjectNode().put("text", "short\n" + "y".repeat(250) + "\nend");

        JsonNode fitted = budget.fit(out);

        assertThat(fitted.path("text").asString())
                .isEqualTo("short\n" + "y".repeat(100) + " … [line cut: 150 more characters]\nend");
        assertThat(fitted.path("_trimmed").asString()).contains("1 line over 100 characters cut");
    }

    @Test
    void trailingArrayItemsAreDroppedToFitAndTheFlagAndNoteAreSet() {
        OutputBudget budget = new OutputBudget(OutputBudget.MIN_BYTES, 2000);
        ObjectNode out = mapper.createObjectNode().put("truncated", false);
        ArrayNode items = out.putArray("matches");
        for (int i = 0; i < 500; i++) {
            items.addObject().put("path", "p" + i).put("line", i + 1).put("text", "t".repeat(30));
        }

        JsonNode fitted = budget.fit(out);

        assertThat(mapper.writeValueAsBytes(fitted).length).isLessThanOrEqualTo(OutputBudget.MIN_BYTES);
        assertThat(fitted.path("matches").size()).isBetween(10, 499);
        assertThat(fitted.path("matches").get(0).path("path").asString()).isEqualTo("p0");
        assertThat(fitted.path("truncated").asBoolean()).isTrue();
        assertThat(fitted.path("_trimmed").asString())
                .contains("dropped from the end")
                .contains("4096 byte budget");
        assertThat(out.path("matches").size()).as("argument unchanged").isEqualTo(500);
    }

    @Test
    void aLongStringIsCutAtALineBoundaryWithTheNumberOfLinesLeft() {
        OutputBudget budget = new OutputBudget(OutputBudget.MIN_BYTES, 2000);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 1000; i++) {
            text.append("line ").append(i).append('\n');
        }
        ObjectNode out = mapper.createObjectNode().put("check", "c").put("excerpt", text.toString());

        JsonNode fitted = budget.fit(out);

        String excerpt = fitted.path("excerpt").asString();
        assertThat(mapper.writeValueAsBytes(fitted).length).isLessThanOrEqualTo(OutputBudget.MIN_BYTES);
        assertThat(excerpt).startsWith("line 0\nline 1\n").containsPattern("line \\d+\n… \\[cut: \\d+ more lines]$");
        assertThat(fitted.path("check").asString()).isEqualTo("c");
    }

    @Test
    void aLoneArrayItemKeepsItsPlaceAndHasItsTextCut() {
        OutputBudget budget = new OutputBudget(OutputBudget.MIN_BYTES, 2000);
        ObjectNode out = mapper.createObjectNode();
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            body.append("b").append(i).append('\n');
        }
        out.putArray("threads").addObject().put("id", "t1").put("body", body.toString());

        JsonNode fitted = budget.fit(out);

        assertThat(mapper.writeValueAsBytes(fitted).length).isLessThanOrEqualTo(OutputBudget.MIN_BYTES);
        assertThat(fitted.path("threads")).hasSize(1);
        assertThat(fitted.path("threads").get(0).path("id").asString()).isEqualTo("t1");
        assertThat(fitted.path("threads").get(0).path("body").asString()).startsWith("b0\nb1\n");
    }

    /** An object of {@code n} small fields, too many to fit and none long enough to cut. */
    private ObjectNode manySmallFields(int n) {
        ObjectNode object = mapper.createObjectNode();
        for (int i = 0; i < n; i++) {
            object.put("k" + i, i);
        }
        return object;
    }

    @Test
    void aLoneOversizedItemBecomesAStubWithItsIdAndTitleNotAnEmptyArray() {
        // before F3-3 the only item was dropped: facts: [] and "narrow the request", so the agent never saw it
        OutputBudget budget = new OutputBudget(OutputBudget.MIN_BYTES, 2000);
        ObjectNode out = mapper.createObjectNode();
        ObjectNode fact = out.putArray("facts").addObject();
        fact.put("id", "F1")
                .put("kind", "risk")
                .put("source", "git")
                .put("commit", "c")
                .put("title", "the one");
        fact.set("payload", manySmallFields(20_000));

        JsonNode fitted = budget.fit(out);

        assertThat(size(fitted)).isLessThanOrEqualTo(OutputBudget.MIN_BYTES);
        assertThat(fitted.path("facts")).hasSize(1);
        JsonNode kept = fitted.path("facts").get(0);
        assertThat(kept.path("id").asString()).isEqualTo("F1");
        assertThat(kept.path("title").asString()).isEqualTo("the one");
        assertThat(kept.path("payload").isObject()).isTrue();
        assertThat(kept.path("payload").path(OutputBudget.STUB_MARKER).asString())
                .contains("Narrow the request");
        assertThat(fitted.path("_trimmed").asString()).contains("1 object too large shown as a stub");
    }

    @Test
    void aLargeObjectOutsideAnyArrayIsMadeAStubAndItsSiblingsStay() {
        // before F3-4 an object outside an array was never trimmed
        OutputBudget budget = new OutputBudget(OutputBudget.MIN_BYTES, 2000);
        ObjectNode out = mapper.createObjectNode().put("pr", 7).put("truncated", false);
        out.set("big", manySmallFields(20_000));
        out.putObject("small").put("a", 1);

        JsonNode fitted = budget.fit(out);

        assertThat(size(fitted)).isLessThanOrEqualTo(OutputBudget.MIN_BYTES);
        assertThat(fitted.path("pr").asInt()).isEqualTo(7);
        assertThat(fitted.path("small")).isEqualTo(mapper.createObjectNode().put("a", 1));
        assertThat(fitted.path("big").path(OutputBudget.STUB_MARKER).asString()).contains("bytes");
        assertThat(fitted.path("truncated").asBoolean()).isTrue();
    }

    @Test
    void aStubKeepsShortScalarsAndEmptiesItsContainers() {
        OutputBudget budget = new OutputBudget(OutputBudget.MIN_BYTES, 2000);
        ObjectNode out = mapper.createObjectNode();
        ObjectNode item =
                out.putArray("items").addObject().put("id", "x").put("n", 3).put("ok", true);
        item.putArray("list").add(manySmallFields(10_000));
        item.putObject("nested").set("deep", manySmallFields(10_000));

        JsonNode kept = budget.fit(out).path("items").get(0);

        assertThat(kept.path("id").asString()).isEqualTo("x");
        assertThat(kept.path("n").asInt()).isEqualTo(3);
        assertThat(kept.path("ok").asBoolean()).isTrue();
        assertThat(kept.path("list").isArray()).isTrue();
        assertThat(kept.path("nested").isObject()).isTrue();
    }

    @Test
    void anErrorsMessageAndDetailsAreCutToTheBudgetDetailsFirst() {
        OutputBudget budget = new OutputBudget(OutputBudget.MIN_BYTES, 2000);
        ToolResult.ToolError small = new ToolResult.ToolError("invalid_input", "short", "also short");
        assertThat(budget.fit(small)).isSameAs(small);

        ToolResult.ToolError big = new ToolResult.ToolError("invalid_input", "m".repeat(100_000), "d".repeat(100_000));
        ToolResult.ToolError fitted = budget.fit(big);

        assertThat(fitted.code()).isEqualTo("invalid_input");
        int bytes = fitted.message().length() + fitted.details().orElseThrow().length();
        assertThat(bytes).isLessThanOrEqualTo(OutputBudget.MIN_BYTES);
        assertThat(fitted.message()).startsWith("mmm").contains("more characters]");
        assertThat(fitted.details().orElseThrow()).startsWith("ddd").contains("more characters]");

        ToolResult.ToolError longDetails = new ToolResult.ToolError("x", "keep me", "d".repeat(100_000));
        assertThat(budget.fit(longDetails).message()).isEqualTo("keep me");
    }

    @Test
    void anErrorEchoingTheAgentsInputFitsTheBudgetThroughTheRegistry() {
        Fixture f = new Fixture(Map.of(), 8192);
        String name = "t".repeat(500_000);

        ToolResult result = f.registry.call(f.scope, name, mapper.createObjectNode());

        assertThat(result.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("tool_not_found");
            assertThat(e.message().length()).isLessThanOrEqualTo(8192);
        });
    }

    @Test
    void factsWithOneHugeObjectPayloadKeepTheFactThroughTheTool() {
        Fixture f = new Fixture(Map.of());
        StringBuilder payload = new StringBuilder("{");
        for (int i = 0; i < 40_000; i++) {
            payload.append(i == 0 ? "" : ",")
                    .append("\"k")
                    .append(i)
                    .append("\":")
                    .append(i);
        }
        payload.append('}');
        f.facts.save(new FactsPack(
                PR,
                f.head,
                f.head,
                PrContextFixture.SYNCED,
                List.of(new Fact("F1", FactKind.TEXT_SIGNAL, FactSource.GIT, f.head, "huge", payload.toString()))));

        JsonNode out = f.ok("facts", mapper.createObjectNode());

        assertThat(size(out)).isLessThanOrEqualTo(BUDGET);
        assertThat(out.path("facts")).hasSize(1);
        assertThat(out.path("facts").get(0).path("id").asString()).isEqualTo("F1");
        assertThat(out.path("facts").get(0).path("title").asString()).isEqualTo("huge");
        assertValid("facts", out);
    }

    @Test
    void controlCharactersCountAsTheirEscapes() {
        OutputBudget budget = new OutputBudget(OutputBudget.MIN_BYTES, 100_000);
        ObjectNode out = mapper.createObjectNode().put("excerpt", "\u0001".repeat(5000));

        JsonNode fitted = budget.fit(out);

        assertThat(mapper.writeValueAsBytes(fitted).length).isLessThanOrEqualTo(OutputBudget.MIN_BYTES);
        assertThat(fitted.path("excerpt").asString()).contains("more characters]");
    }

    @Test
    void multiByteTextIsMeasuredInBytes() {
        OutputBudget budget = new OutputBudget(OutputBudget.MIN_BYTES, 2000);
        ObjectNode out = mapper.createObjectNode();
        ArrayNode lines = out.putArray("lines");
        for (int i = 0; i < 400; i++) {
            lines.addObject().put("n", i + 1).put("text", "😀".repeat(10));
        }

        JsonNode fitted = budget.fit(out);

        assertThat(mapper.writeValueAsBytes(fitted).length).isLessThanOrEqualTo(OutputBudget.MIN_BYTES);
        assertThat(fitted.path("lines").size()).isLessThan(400);
    }

    @Test
    void aBudgetBelowTheMinimumIsRefused() {
        assertThatThrownBy(() -> new OutputBudget(OutputBudget.MIN_BYTES - 1, 2000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OutputBudget(OutputBudget.MIN_BYTES, OutputBudget.MIN_LINE_CHARS - 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // --- Every tool through the registry

    @Test
    void sourceOnAMinifiedSingleLineFileFitsTheBudget() {
        Fixture f = new Fixture(Map.of("dist/app.min.js", "z".repeat(1_900_000)));

        JsonNode out = f.ok(
                "source",
                mapper.createObjectNode().put("path", "dist/app.min.js").put("side", "HEAD"));

        assertThat(size(out)).isLessThanOrEqualTo(BUDGET);
        assertThat(out.path("lines").get(0).path("text").asString())
                .endsWith(" … [line cut: " + (1_900_000 - 2000) + " more characters]");
        assertValid("source", out);
    }

    @Test
    void sourceOnAManyLineFileFitsTheBudgetAndKeepsTheFirstLines() {
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= 20_000; i++) {
            text.append("int line").append(i).append(" = ").append(i).append(";\n");
        }
        Fixture f = new Fixture(Map.of("src/Big.java", text.toString()));

        JsonNode out = f.ok(
                "source", mapper.createObjectNode().put("path", "src/Big.java").put("side", "HEAD"));

        assertThat(size(out)).isLessThanOrEqualTo(BUDGET);
        assertThat(out.path("lines").get(0).path("n").asInt()).isEqualTo(1);
        assertThat(out.path("lines").size()).isBetween(500, 19_999);
        assertThat(out.path("_trimmed").asString()).contains("from and to");
        assertValid("source", out);
    }

    @Test
    void grepWithLongMatchingLinesFitsTheBudget() {
        Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < 50; i++) {
            files.put("gen/f" + i + ".js", ("needle " + "q".repeat(5000) + "\n").repeat(5));
        }
        Fixture f = new Fixture(files);

        JsonNode out = f.ok("grep", mapper.createObjectNode().put("pattern", "needle"));

        assertThat(size(out)).isLessThanOrEqualTo(BUDGET);
        assertThat(out.path("truncated").asBoolean()).isTrue();
        // The git port already cuts match text at GrepMatch.MAX_TEXT_BYTES, so only the marker's shape is fixed here
        String text = out.path("matches").get(0).path("text").asString();
        assertThat(text).containsPattern("\\[line cut: [0-9]+ more characters]$");
        assertThat(text.substring(0, text.indexOf(" … [line cut:"))).hasSizeLessThanOrEqualTo(2000);
        assertValid("grep", out);
    }

    @Test
    void factsWithLargePayloadsFitTheBudget() {
        Fixture f = new Fixture(Map.of());
        List<Fact> list = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            list.add(new Fact(
                    "F" + i,
                    FactKind.TEXT_SIGNAL,
                    FactSource.GIT,
                    f.head,
                    "signal " + i,
                    "{\"text\":\"" + "w".repeat(10_000) + "\"}"));
        }
        f.facts.save(new FactsPack(PR, f.head, f.head, PrContextFixture.SYNCED, list));

        JsonNode out = f.ok("facts", mapper.createObjectNode());

        assertThat(size(out)).isLessThanOrEqualTo(BUDGET);
        assertThat(out.path("facts").size()).isBetween(1, 39);
        assertValid("facts", out);
    }

    @Test
    void threadsAndPrBodyFitTheBudget() {
        Fixture f = new Fixture(Map.of());
        List<ReviewThread> threads = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            threads.add(new ReviewThread(
                    "t" + i,
                    Optional.of(RepoPath.of("a.txt")),
                    Optional.of(1),
                    false,
                    List.of(new ThreadComment("bob", ("body " + i + "\n").repeat(400), PrContextFixture.SYNCED))));
        }
        String body = ("PR body line\n").repeat(20_000);
        PrContext ctx = new PrContext(
                PR, "t", "alice", body, "OPEN", "master", f.head, List.of(), List.of(), List.of(), threads);
        f.snapshots.save(new PrSnapshot(
                PR,
                "t",
                "alice",
                "https://example.test/pull/7",
                "master",
                f.head,
                f.head,
                f.head,
                PrContextFixture.SYNCED,
                ctx));

        JsonNode threadsOut = f.ok("github_threads", mapper.createObjectNode());
        JsonNode prOut = f.ok("github_pr", mapper.createObjectNode());

        assertThat(size(threadsOut)).isLessThanOrEqualTo(BUDGET);
        assertThat(size(prOut)).isLessThanOrEqualTo(BUDGET);
        assertThat(prOut.path("body").asString()).startsWith("PR body line\n").contains("more lines]");
        assertValid("github_threads", threadsOut);
        assertValid("github_pr", prOut);
    }

    @Test
    void theBudgetIsConfigurable() {
        Fixture f = new Fixture(Map.of("dist/app.min.js", "z".repeat(1_900_000)), 8192);

        JsonNode out = f.ok(
                "source",
                mapper.createObjectNode().put("path", "dist/app.min.js").put("side", "HEAD"));

        assertThat(size(out)).isLessThanOrEqualTo(8192);
        assertThat(out.path("_trimmed").asString()).contains("8192 byte budget");
    }

    @Test
    void aRegistryBudgetBelowTheMinimumIsRefused() {
        assertThatThrownBy(() -> new Fixture(Map.of(), ReadTools.MIN_OUTPUT_BUDGET_BYTES - 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private int size(JsonNode node) {
        return mapper.writeValueAsBytes(node).length;
    }

    private void assertValid(String tool, JsonNode out) {
        assertThat(validator.validate(contract.get(tool).path("outputSchema"), out))
                .as(tool)
                .isEmpty();
    }

    private final class Fixture {
        final InMemoryGit git;
        final CommitSha head;
        final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        final InMemoryFactsStore facts = new InMemoryFactsStore();
        final ToolRegistry registry;
        final ReviewScope scope;

        Fixture(Map<String, String> files) {
            this(files, BUDGET);
        }

        Fixture(Map<String, String> files, int budget) {
            git = InMemoryGit.of(
                    new RepoSpec(List.of(new RepoSpec.CommitSpec("head", List.of(), files, Map.of())), Map.of()));
            head = git.sha("head");
            registry = ReadTools.createRegistry(snapshots, facts, git, mapper, budget);
            scope = new ReviewScope(JobId.of("01JDTEST00000000000000000A"), PR, head, head, Set.of());
        }

        JsonNode ok(String tool, JsonNode args) {
            ToolResult result = registry.call(scope, tool, args);
            assertThat(result.error()).as(tool).isEmpty();
            return result.data().orElseThrow();
        }
    }
}
