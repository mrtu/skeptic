package dev.joao.skeptic.mcp.nav;

import static dev.joao.skeptic.mcp.nav.NavFixture.CONTROLLER;
import static dev.joao.skeptic.mcp.nav.NavFixture.FAST_RUN;
import static dev.joao.skeptic.mcp.nav.NavFixture.HANDLE;
import static dev.joao.skeptic.mcp.nav.NavFixture.HELPER;
import static dev.joao.skeptic.mcp.nav.NavFixture.RUN;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A navigation tool reads its index gate, its queries and its lookups in one snapshot (F18-1), says when the index
 * is busy (APP4-1), names skipped files on lists that are not empty (F18-3), matches a skipped Java file's tests by
 * name (F18-2) and says when the index records only {@code main} entry points (APP4-2).
 */
final class NavSnapshotTest {

    /**
     * Facts that answer {@code outside} to every read made around a snapshot and hand a snapshot's query
     * {@code inside}, as a re-index or a prune landing between two reads would.
     */
    @SuppressWarnings("unchecked")
    private static CodeFacts split(CodeFacts outside, CodeFacts inside) {
        return (CodeFacts) Proxy.newProxyInstance(
                CodeFacts.class.getClassLoader(), new Class<?>[] {CodeFacts.class}, (proxy, method, args) -> {
                    if (method.getName().equals("snapshot")) {
                        return ((Function<CodeFacts, Object>) args[0]).apply(inside);
                    }
                    try {
                        return method.invoke(outside, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static ToolRegistry registry(NavFixture f, CodeIntel intel, CodeFacts facts) {
        ToolRegistry registry = ReadTools.createRegistry(
                new InMemoryPrSnapshots(),
                new InMemoryFactsStore(),
                f.git,
                f.mapper,
                ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);
        NavTools.register(registry, intel, facts, f.git, Optional.of(f.errorSource), f.mapper, false);
        return registry;
    }

    @Test
    void theGateAndTheQueryReadOneSnapshot() {
        NavFixture f = new NavFixture();
        // Around the snapshot head was pruned. Inside it, head is ready
        f.facts.state(f.aHead, Optional.empty());
        ToolRegistry registry = registry(f, f.intel, split(f.facts, f.memory));

        JsonNode callers = f.ok(registry.call(f.scopeA, "callers", f.symbolArgs(FAST_RUN)));
        JsonNode tests = f.ok(registry.call(f.scopeA, "tests_for", f.symbolArgs(HELPER)));
        JsonNode callees = f.ok(registry.call(f.scopeA, "callees", f.symbolArgs(RUN)));

        assertThat(callers.get("sites")).hasSize(2);
        assertThat(tests.get("testsFrom").asString()).isEqualTo("entry_points");
        assertThat(callees.get("sites")).hasSize(2);
    }

    @Test
    void theQueriesReadTheSnapshotsFacts() {
        NavFixture f = new NavFixture();
        List<Object> readers = new ArrayList<>();
        CodeIntel reading = (CodeIntel) Proxy.newProxyInstance(
                CodeIntel.class.getClassLoader(), new Class<?>[] {CodeIntel.class}, (proxy, method, args) -> {
                    if (method.getName().equals("reading")) {
                        readers.add(args[0]);
                        return proxy;
                    }
                    try {
                        return method.invoke(f.intel, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        CodeFacts facts = split(f.facts, f.memory);

        f.ok(registry(f, reading, facts).call(f.scopeA, "callers", f.symbolArgs(FAST_RUN)));

        assertThat(readers).containsExactly(f.memory);
    }

    @Test
    void anIndexWhoseReadersAreAllBusyIsIndexBusyNotAnEmptyResult() {
        NavFixture f = new NavFixture();
        CodeFacts throwing = (CodeFacts) Proxy.newProxyInstance(
                CodeFacts.class.getClassLoader(), new Class<?>[] {CodeFacts.class}, (proxy, method, args) -> {
                    throw new IndexBusyException("every reader busy", new RuntimeException());
                });

        for (Map.Entry<String, ObjectNode> tool : f.sampleArgs().entrySet()) {
            ToolResult result = registry(f, f.intel, throwing).call(f.scopeA, tool.getKey(), tool.getValue());

            assertThat(result.isSuccess()).as(tool.getKey()).isFalse();
            assertThat(result.error().orElseThrow().code()).as(tool.getKey()).isEqualTo("index_busy");
            assertThat(result.error().orElseThrow().message()).contains("not an empty result");
        }
    }

    @Test
    void aJavaFileWithNoIndexedSymbolHasItsTestsMatchedByNameWithTheSkippedCount() {
        NavFixture f = new NavFixture(false);
        f.memory.at(f.aHead).skippedUnits(1);

        JsonNode out = f.ok(
                f.registry().call(f.scopeA, "tests_for", f.args().put("path", "src/main/java/io/x/ServiceRetry.java")));

        assertThat(out.get("byName").asBoolean()).isTrue();
        assertThat(out.get("testsFrom").asString()).isEqualTo("file_names");
        assertThat(out.get("tests").get(0).get("testClass").asString()).isEqualTo("ServiceRetryTest");
        assertThat(out.get("note").asString())
                .contains("no symbol declared in this file")
                .contains("skipped 1");
    }

    @Test
    void aNonJavaFileWithNoSymbolStillSaysSo() {
        NavFixture f = new NavFixture(false);

        JsonNode out = f.ok(f.registry().call(f.scopeA, "tests_for", f.args().put("path", "README.md")));

        assertThat(out.get("tests")).isEmpty();
        assertThat(out.get("note").asString()).contains("No Java symbol is declared");
    }

    @Test
    void listsThatAreNotEmptyNameTheFilesTheIndexSkipped() {
        NavFixture f = new NavFixture();
        f.memory.at(f.aHead).skippedUnits(2);

        JsonNode callers = f.ok(f.registry().call(f.scopeA, "callers", f.symbolArgs(FAST_RUN)));
        JsonNode paths = f.ok(f.registry().call(f.scopeA, "paths_to_entry_points", f.symbolArgs(HELPER)));
        JsonNode tests = f.ok(f.registry().call(f.scopeA, "tests_for", f.symbolArgs(HELPER)));
        JsonNode diff = f.ok(f.registry().call(f.scopeA, "call_graph_diff", f.args()));

        assertThat(callers.get("sites")).isNotEmpty();
        assertThat(callers.get("note").asString())
                .contains("skipped 2 source files")
                .contains("incomplete");
        assertThat(paths.get("paths")).isNotEmpty();
        assertThat(paths.get("note").asString()).contains("skipped 2 source files");
        assertThat(tests.get("note").asString()).contains("skipped 2 source files");
        assertThat(diff.get("note").asString())
                .contains("skipped 2 source files")
                .contains("added or removed");
    }

    @Test
    void aCleanIndexAddsNoSkippedNote() {
        NavFixture f = new NavFixture();

        JsonNode callers = f.ok(f.registry().call(f.scopeA, "callers", f.symbolArgs(FAST_RUN)));

        assertThat(callers.path("note").asString("")).doesNotContain("skipped");
    }

    @Test
    void pathsSayWhenTheIndexRecordsOnlyMainEntryPoints() {
        NavFixture f = new NavFixture();
        f.stub.paths(
                HELPER,
                new PathResult(
                        List.of(new EntryPath(
                                new EntryPointFact(
                                        HANDLE, EntryPointKind.TEST, "Test ServiceTest#runs", false, Map.of()),
                                List.of(NavFixture.site(
                                        HANDLE, HELPER, CONTROLLER, 5, Confidence.RESOLVED, Optional.empty(), 1)))),
                        false,
                        Set.of(EntryPointKind.MAIN),
                        true));
        f.stub.paths(RUN, new PathResult(List.of(), false, Set.of(EntryPointKind.MAIN), true));

        JsonNode found = f.ok(f.registry().call(f.scopeA, "paths_to_entry_points", f.symbolArgs(HELPER)));
        JsonNode none = f.ok(f.registry().call(f.scopeA, "paths_to_entry_points", f.symbolArgs(RUN)));

        assertThat(found.get("note").asString()).contains("only main methods").contains("@Test count as tests");
        assertThat(none.get("note").asString()).contains("only main methods").contains("GraphQL resolvers");
    }

    @Test
    void pathsOverEveryEntryPointKindAddNoCoverageNote() {
        NavFixture f = new NavFixture();

        JsonNode found = f.ok(f.registry().call(f.scopeA, "paths_to_entry_points", f.symbolArgs(HELPER)));

        assertThat(found.path("note").asString("")).doesNotContain("only main methods");
    }
}
