package dev.joao.skeptic.mcp.nav;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A commit that is not indexed, still indexing or failed is an error naming the side, the commit and the state, for
 * every tool and both sides, never an empty list that reads as "no callers" (DESIGN §9.4).
 */
final class IndexStateTest {
    private static final Map<String, String> CODES = Map.of(
            "missing", "not_indexed",
            "INDEXING", "indexing",
            "FAILED", "index_failed");

    /** Tools that read one side, chosen with {@code side}. */
    private static final List<String> ONE_SIDE =
            List.of("symbol", "definition", "callers", "callees", "overrides", "paths_to_entry_points");

    /** Tools that compare the merge-base with head, so both must be indexed. */
    private static final List<String> BOTH_SIDES = List.of("call_graph_diff", "compile_errors");

    static Stream<Arguments> cases() {
        Stream.Builder<Arguments> out = Stream.builder();
        for (String state : CODES.keySet()) {
            for (String side : List.of("BASE", "HEAD")) {
                for (String tool : ONE_SIDE) {
                    out.add(Arguments.of(tool, side, state, true));
                }
                for (String tool : BOTH_SIDES) {
                    out.add(Arguments.of(tool, side, state, false));
                }
            }
        }
        return out.build();
    }

    private static Optional<IndexStatus.State> state(String name) {
        return name.equals("missing") ? Optional.empty() : Optional.of(IndexStatus.State.valueOf(name));
    }

    @ParameterizedTest(name = "{0} with {1} {2}")
    @MethodSource("cases")
    void anUnreadyCommitIsAnErrorThatSaysSo(String tool, String side, String stateName, boolean takesSide) {
        NavFixture f = new NavFixture();
        CommitSha commit = side.equals("BASE") ? f.aBase : f.aHead;
        f.facts.state(commit, state(stateName));
        ToolRegistry registry = f.registry();
        ObjectNode args = f.sampleArgs().get(tool);
        if (takesSide) {
            args.put("side", side);
        }

        ToolResult result = registry.call(f.scopeA, tool, args);

        ToolResult.ToolError error = result.error().orElseThrow(() -> new AssertionError(tool + " gave " + result));
        assertThat(error.code()).isEqualTo(CODES.get(stateName));
        assertThat(error.message())
                .contains(side + " commit " + commit.shortHex())
                .contains("not an empty result");
        assertThat(error.details().orElseThrow()).contains(commit.hex());
        // Nothing was asked of the graph about a commit that is not ready
        assertThat(f.intel.seen).doesNotContain(commit);
    }

    @ParameterizedTest(name = "tests_for with head {0}")
    @MethodSource("states")
    void testsForWithoutAHeadIndexMatchesTestFilesByNameAndSaysSo(String stateName) {
        NavFixture f = new NavFixture();
        f.facts.state(f.aHead, state(stateName));
        ToolRegistry registry = f.registry();

        JsonNode out = f.ok(registry.call(f.scopeA, "tests_for", f.symbolArgs(NavFixture.HELPER)));

        assertThat(out.get("byName").asBoolean()).isTrue();
        List<String> classes = new java.util.ArrayList<>();
        out.get("tests").forEach(t -> {
            classes.add(t.get("testClass").asString());
            assertThat(t.get("testMethod").asString()).isEqualTo("*");
            assertThat(t.get("referenceKind").asString()).isEqualTo("name");
            assertThat(t.get("line").asInt()).isEqualTo(1);
        });
        assertThat(classes).containsExactlyInAnyOrder("ServiceIT", "ServiceRetryTest", "ServiceTest");
        assertThat(out.get("note").asString())
                .contains("Matched by file name only")
                .contains(CODES.get(stateName))
                .contains("\"Service\"");
        assertThat(f.intel.seen).isEmpty();

        JsonNode byPath = f.ok(registry.call(f.scopeA, "tests_for", f.args().put("path", NavFixture.SERVICE)));
        assertThat(byPath.get("tests")).hasSize(3);
        assertThat(byPath.get("byName").asBoolean()).isTrue();
    }

    static Stream<String> states() {
        return CODES.keySet().stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("states")
    void aBaseThatIsNotReadyDoesNotStopHeadQueries(String stateName) {
        NavFixture f = new NavFixture();
        f.facts.state(f.aBase, state(stateName));

        JsonNode out = f.ok(f.registry().call(f.scopeA, "callers", f.symbolArgs(NavFixture.RUN)));

        assertThat(out.get("sites")).hasSize(1);
    }
}
