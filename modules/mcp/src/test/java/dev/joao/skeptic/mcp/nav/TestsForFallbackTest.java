package dev.joao.skeptic.mcp.nav;

import static dev.joao.skeptic.mcp.nav.NavFixture.HANDLE;
import static dev.joao.skeptic.mcp.nav.NavFixture.HELPER;
import static dev.joao.skeptic.mcp.nav.NavFixture.RUN;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * {@code tests_for} on an index without {@code TEST} entry points (FIX-18 M3-1): methods annotated {@code @Test} are
 * the tests, else test files are matched by name, and the answer says which ({@code testsFrom}). A failed file listing
 * is {@code unavailable}, never an empty list (M3-3).
 */
final class TestsForFallbackTest {

    private static List<String> methods(JsonNode out) {
        List<String> names = new ArrayList<>();
        out.get("tests")
                .forEach(t -> names.add(t.get("testClass").asString() + "#"
                        + t.get("testMethod").asString()));
        return names;
    }

    @Test
    void withTestEntryPointsTheyAreTheTests() {
        NavFixture f = new NavFixture();

        JsonNode out = f.ok(f.registry().call(f.scopeA, "tests_for", f.symbolArgs(HELPER)));

        assertThat(methods(out)).containsExactlyInAnyOrder("io.x.ServiceTest#runs", "io.x.ServiceTest#usesLambda");
        assertThat(out.get("testsFrom").asString()).isEqualTo("entry_points");
        assertThat(out.get("byName").asBoolean()).isFalse();
    }

    @Test
    void withoutTestEntryPointsMethodsAnnotatedTestAreTheTests() {
        NavFixture f = new NavFixture(false);

        JsonNode out = f.ok(f.registry().call(f.scopeA, "tests_for", f.symbolArgs(HELPER)));

        assertThat(methods(out)).containsExactlyInAnyOrder("io.x.ServiceTest#runs", "io.x.ServiceTest#usesLambda");
        assertThat(out.get("testsFrom").asString()).isEqualTo("test_annotations");
        assertThat(out.get("byName").asBoolean()).isFalse();
        assertThat(out.get("tests").get(0).get("depth").asInt()).isEqualTo(1);
        assertThat(out.get("note").asString()).contains("@Test").contains("no test entry points");
    }

    @Test
    void anAnnotatedTestReachedOnlyThroughCallsIsFound() {
        NavFixture f = new NavFixture(false);

        JsonNode out = f.ok(f.registry().call(f.scopeA, "tests_for", f.args().put("path", NavFixture.SERVICE)));

        assertThat(methods(out)).contains("io.x.ServiceTest#runs");
        assertThat(out.get("testsFrom").asString()).isEqualTo("test_annotations");
    }

    @Test
    void withoutTestEntryPointsOrAnAnnotatedTestThatReachesItTestFilesAreMatchedByName() {
        NavFixture f = new NavFixture(false);

        JsonNode out = f.ok(f.registry().call(f.scopeA, "tests_for", f.symbolArgs(RUN)));

        assertThat(out.get("byName").asBoolean()).isTrue();
        assertThat(out.get("testsFrom").asString()).isEqualTo("file_names");
        assertThat(methods(out)).containsExactlyInAnyOrder("ServiceTest#*", "ServiceIT#*", "ServiceRetryTest#*");
        assertThat(out.get("note").asString())
                .contains("Matched by file name only")
                .contains("no test entry points")
                .contains("no @Test method reaches it");
    }

    @Test
    void withTestEntryPointsAMissIsAnswered() {
        NavFixture f = new NavFixture();

        JsonNode out = f.ok(f.registry().call(f.scopeA, "tests_for", f.symbolArgs(HANDLE)));

        assertThat(out.get("tests")).isEmpty();
        assertThat(out.get("byName").asBoolean()).isFalse();
        assertThat(out.get("testsFrom").asString()).isEqualTo("entry_points");
    }

    @Test
    void anUnindexedHeadMatchesByNameAndSaysSo() {
        NavFixture f = new NavFixture();
        f.facts.state(f.aHead, Optional.empty());

        JsonNode out = f.ok(f.registry().call(f.scopeA, "tests_for", f.symbolArgs(HELPER)));

        assertThat(out.get("testsFrom").asString()).isEqualTo("file_names");
        assertThat(out.get("tests")).hasSize(3);
    }

    @Test
    void aFileListingWithNoJavaFileIsUnavailableNotAnEmptyList() {
        NavFixture f = new NavFixture();
        f.facts.state(f.cHead, Optional.of(IndexStatus.State.INDEXING));

        ToolResult result = f.registry().call(f.scopeC, "tests_for", f.args().put("symbol", "io.c.Thing#run()"));

        ToolResult.ToolError error = result.error().orElseThrow(() -> new AssertionError("gave " + result));
        assertThat(error.code()).isEqualTo("unavailable");
        assertThat(error.message()).contains("not an empty result").contains("grep");
    }
}
