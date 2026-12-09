package dev.joao.skeptic.mcp.nav;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.auth.TokenIssuers;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * As MCP-1's {@code TokenScopingTest}: a token yields its own review's scope, and the navigation tools read only that
 * review's merge-base and head. No argument can name another commit, and another review's symbols are invisible.
 */
final class NavScopingTest {
    private final NavFixture f = new NavFixture();
    private final ToolRegistry registry =
            f.registry(true, dev.joao.skeptic.mcp.read.ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);
    private final TokenIssuer issuer = TokenIssuers.inMemory(new AtomicLong()::get);

    private ReviewScope resolve(ReviewScope scope) {
        issuer.issue(scope.equals(f.scopeA) ? f.scopeB : f.scopeA, Duration.ofHours(1));
        return issuer.validate(issuer.issue(scope, Duration.ofHours(1))).orElseThrow();
    }

    @Test
    void everyToolReadsOnlyThePinnedCommitsOfItsOwnReview() {
        ReviewScope a = resolve(f.scopeA);
        for (Map.Entry<String, ObjectNode> sample : f.sampleArgs().entrySet()) {
            for (String side : List.of("BASE", "HEAD")) {
                ObjectNode args = sample.getValue().deepCopy();
                if (!List.of("call_graph_diff", "compile_errors", "tests_for").contains(sample.getKey())) {
                    args.put("side", side);
                }
                registry.call(a, sample.getKey(), args);
            }
        }
        for (String pending : NavTools.PENDING_TOOLS) {
            registry.call(a, pending, f.args());
        }

        Set<CommitSha> pinned = Set.of(f.aBase, f.aHead);
        assertThat(f.facts.seen).isNotEmpty().isSubsetOf(pinned);
        assertThat(f.intel.seen).isNotEmpty().isSubsetOf(pinned);
        assertThat(f.facts.seen).contains(f.aBase, f.aHead);
        assertThat(f.intel.seen).contains(f.aBase, f.aHead);
    }

    @Test
    void theOtherReviewsToolsReadOnlyItsCommits() {
        ReviewScope b = resolve(f.scopeB);
        for (Map.Entry<String, ObjectNode> sample : f.sampleArgs().entrySet()) {
            registry.call(b, sample.getKey(), sample.getValue());
        }

        assertThat(f.facts.seen).isNotEmpty().isSubsetOf(Set.of(f.bBase, f.bHead));
        assertThat(f.intel.seen).isSubsetOf(Set.of(f.bBase, f.bHead));
    }

    @Test
    void anotherReviewsSymbolsAreInvisible() {
        ReviewScope a = resolve(f.scopeA);
        ReviewScope b = resolve(f.scopeB);
        ObjectNode secret = f.symbolArgs(NavFixture.ONLY_IN_B);

        for (String tool : List.of("callees", "overrides", "paths_to_entry_points", "callers", "tests_for")) {
            for (String side : List.of("BASE", "HEAD")) {
                ObjectNode args = secret.deepCopy();
                if (!tool.equals("tests_for")) {
                    args.put("side", side);
                }
                ToolResult result = registry.call(a, tool, args);
                assertThat(result.error().map(ToolResult.ToolError::code))
                        .as(tool)
                        .contains("unknown_symbol");
                assertThat(result.toString()).doesNotContain("Secret.java");
            }
        }
        JsonNode inA = f.ok(registry.call(a, "symbol", f.args().put("query", "hidden")));
        assertThat(inA.get("symbols")).isEmpty();
        JsonNode inB = f.ok(registry.call(b, "symbol", f.args().put("query", "hidden")));
        assertThat(inB.get("symbols").get(0).get("id").asString()).isEqualTo(NavFixture.ONLY_IN_B.value());
        ObjectNode position = f.args()
                .put("path", "src/main/java/io/y/Secret.java")
                .put("line", 4)
                .put("col", 1);
        ToolResult inAAtPosition = registry.call(a, "definition", position);
        assertThat(inAAtPosition.error().map(ToolResult.ToolError::code)).contains("not_found");
        assertThat(inAAtPosition.toString()).doesNotContain("hidden");
        f.stub.definitionAt(
                dev.joao.skeptic.core.model.RepoPath.of("src/main/java/io/y/Secret.java"),
                4,
                f.memory.symbol(f.bHead, NavFixture.ONLY_IN_B).orElseThrow());
        assertThat(f.ok(registry.call(b, "definition", position)).get("symbol").asString())
                .isEqualTo(NavFixture.ONLY_IN_B.value());
    }

    @Test
    void noArgumentCanNameACommitOrAnotherReview() {
        ReviewScope a = resolve(f.scopeA);
        for (Map.Entry<String, ObjectNode> sample : f.sampleArgs().entrySet()) {
            for (String field : List.of("commit", "base", "head", "pr", "job", "sha")) {
                ObjectNode args = sample.getValue().deepCopy().put(field, f.bHead.hex());
                ToolResult result = registry.call(a, sample.getKey(), args);
                assertThat(result.error().map(ToolResult.ToolError::code))
                        .as(sample.getKey() + " with " + field)
                        .contains("invalid_input");
            }
            ObjectNode otherSide = sample.getValue().deepCopy().put("side", f.bHead.hex());
            assertThat(registry.call(a, sample.getKey(), otherSide).isSuccess())
                    .as(sample.getKey())
                    .isFalse();
        }
        assertThat(f.facts.seen).doesNotContain(f.bBase, f.bHead);
        assertThat(f.intel.seen).doesNotContain(f.bBase, f.bHead);
    }
}
