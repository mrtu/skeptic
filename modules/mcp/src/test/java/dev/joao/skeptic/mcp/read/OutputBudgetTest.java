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
