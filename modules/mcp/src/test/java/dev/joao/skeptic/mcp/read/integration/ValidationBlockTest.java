package dev.joao.skeptic.mcp.read.integration;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.mcp.internal.read.ToolRegistryImpl;
import dev.joao.skeptic.mcp.internal.read.handlers.SourceHandler;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** The contract's validation blocks are enforced, and oversized blobs are refused. */
final class ValidationBlockTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final InMemoryGit git = InMemoryGit.of(new RepoSpec(
            List.of(new RepoSpec.CommitSpec(
                    "head",
                    List.of(),
                    Map.of(
                            "src/Foo.java",
                            "class Foo {}\n",
                            "gen/Huge.txt",
                            "x".repeat(SourceHandler.MAX_BLOB_BYTES + 1)),
                    Map.of())),
            Map.of()));
    private final ToolRegistry registry =
            ReadTools.createRegistry(new InMemoryPrSnapshots(), new InMemoryFactsStore(), git, mapper);
    private final ReviewScope scope = new ReviewScope(
            JobId.of("01JDTEST00000000000000000A"), PrNumber.of(1), git.sha("head"), git.sha("head"), Set.of());

    @Test
    void linearIdMustMatchThePattern() {
        assertThat(code(registry.call(scope, "linear_issue", args("id", "OA-123"))))
                .isNotEqualTo("validation_error");
        assertThat(code(registry.call(scope, "linear_issue", args("id", "oa-123; rm -rf"))))
                .isEqualTo("validation_error");
    }

    @Test
    void factKindMustBeAKnownKind() {
        assertThat(code(registry.call(scope, "facts", args("kind", "../../etc"))))
                .isEqualTo("validation_error");
    }

    @Test
    void sourceRangeMinimumIsEnforced() {
        ObjectNode bad = args("path", "src/Foo.java").put("side", "HEAD").put("from", 0);
        assertThat(code(registry.call(scope, "source", bad))).isIn("validation_error", "invalid_input");
    }

    @Test
    void oversizedBlobIsRefused() {
        ToolResult huge =
                registry.call(scope, "source", args("path", "gen/Huge.txt").put("side", "HEAD"));
        assertThat(code(huge)).isEqualTo("too_large");
        ToolResult small =
                registry.call(scope, "source", args("path", "src/Foo.java").put("side", "HEAD"));
        assertThat(small.isSuccess()).isTrue();
    }

    @Test
    void nestedPathsOneOfAndUnknownRulesAreChecked() throws Exception {
        JsonNode schema = mapper.readTree("""
                {"validation": {
                  "anchors": {"minItems": 1, "maxItems": 2},
                  "anchors[].side": {"allowedValues": ["BASE", "HEAD"]},
                  "anchor.start": {"minimum": 1},
                  "title": {"maxLength": 3},
                  "oneOf": ["path", "symbol"]
                }}""");
        JsonNode ok = mapper.readTree("""
                {"path": "a", "title": "abc", "anchor": {"start": 1}, "anchors": [{"side": "BASE"}, {"side": "HEAD"}]}""");
        assertThat(check(schema, ok)).isEmpty();

        assertThat(check(schema, mapper.readTree("{\"path\": \"a\", \"anchors\": [{\"side\": \"MID\"}]}")))
                .hasValueSatisfying(m -> assertThat(m).contains("anchors[].side"));
        assertThat(check(schema, mapper.readTree("{\"path\": \"a\", \"anchors\": []}")))
                .isPresent();
        assertThat(check(schema, mapper.readTree("{\"path\": \"a\", \"anchor\": {\"start\": 0}}")))
                .isPresent();
        assertThat(check(schema, mapper.readTree("{\"path\": \"a\", \"title\": \"abcd\"}")))
                .isPresent();
        assertThat(check(schema, mapper.readTree("{}"))).isPresent();
        assertThat(check(schema, mapper.readTree("{\"path\": \"a\", \"symbol\": \"b\"}")))
                .isPresent();

        JsonNode unknown = mapper.readTree("{\"validation\": {\"path\": {\"mystery\": 1}}}");
        assertThat(check(unknown, mapper.readTree("{\"path\": \"a\"}")))
                .as("fails closed")
                .isPresent();
    }

    private Optional<String> check(JsonNode schema, JsonNode args) {
        return ToolRegistryImpl.validateCustomConstraints(schema, args);
    }

    private ObjectNode args(String field, String value) {
        return mapper.createObjectNode().put(field, value);
    }

    private static String code(ToolResult result) {
        return result.error().map(e -> e.code()).orElse("ok");
    }
}
