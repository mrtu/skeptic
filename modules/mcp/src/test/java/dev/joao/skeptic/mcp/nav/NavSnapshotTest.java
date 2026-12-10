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

    /**
     * Wave UXa review, F22-4: a whole-commit diff waits for a parallel call of the same pair. The tool waited inside its
     * snapshot, holding a reader for the whole wait. It asks the root instance first, outside any snapshot, and only
     * then reads its snapshot. A diff of one symbol computes no shared diff, so it goes straight to its snapshot.
     */
    @Test
    void aWholeCommitDiffIsAskedOfTheRootBeforeTheSnapshotIsOpened() {
        NavFixture f = new NavFixture();
        boolean[] inSnapshot = {false};
        List<String> calls = new ArrayList<>();
        CodeFacts facts = (CodeFacts) Proxy.newProxyInstance(
                CodeFacts.class.getClassLoader(), new Class<?>[] {CodeFacts.class}, (proxy, method, args) -> {
                    if (method.getName().equals("snapshot")) {
                        inSnapshot[0] = true;
                        try {
                            @SuppressWarnings("unchecked")
                            Function<CodeFacts, Object> query = (Function<CodeFacts, Object>) args[0];
                            return query.apply(f.facts);
                        } finally {
                            inSnapshot[0] = false;
                        }
                    }
                    try {
                        return method.invoke(f.facts, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        CodeIntel root = (CodeIntel) Proxy.newProxyInstance(
                CodeIntel.class.getClassLoader(), new Class<?>[] {CodeIntel.class}, (proxy, method, args) -> {
                    if (method.getName().equals("graphDiff")) {
                        calls.add((inSnapshot[0] ? "in snapshot " : "outside ")
                                + (((Optional<?>) args[2]).isPresent() ? "symbol" : "whole"));
                    }
                    if (method.getName().equals("reading")) {
                        return proxy;
                    }
                    try {
                        return method.invoke(f.intel, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        ToolRegistry registry = registry(f, root, facts);

        registry.call(f.scopeA, "call_graph_diff", f.args());
        assertThat(calls).containsExactly("outside whole", "in snapshot whole");

        calls.clear();
        registry.call(f.scopeA, "call_graph_diff", f.symbolArgs(RUN));
        assertThat(calls).containsExactly("in snapshot symbol");
    }

    /**
     * Wave UXa review, F22-6: just after a library method's name the queries answer the name, the end-of-name rule,
     * but the tool looked the reference up itself at the column given and said {@code not_found}. It takes the id from
     * the queries and the reference's confidence from where the name is.
     */
    @Test
    void definitionJustAfterALibraryNameAnswersThatName() {
        NavFixture f = new NavFixture();
        dev.joao.skeptic.core.model.SymbolId size = dev.joao.skeptic.core.model.SymbolId.of("java.util.List#size()");
        dev.joao.skeptic.core.model.RepoPath path = dev.joao.skeptic.core.model.RepoPath.of(CONTROLLER);
        dev.joao.skeptic.core.code.ReferenceFact call = new dev.joao.skeptic.core.code.ReferenceFact(
                HANDLE, size, dev.joao.skeptic.core.code.ReferenceKind.CALL, path, 5, 9, 5, 13, Confidence.DISPATCH);
        CodeIntel intel = (CodeIntel) Proxy.newProxyInstance(
                CodeIntel.class.getClassLoader(), new Class<?>[] {CodeIntel.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "reading":
                            return proxy;
                        case "definition":
                            return Optional.empty();
                        case "target":
                            int col = (Integer) args[3];
                            return col >= 9 && col <= 13 ? Optional.of(size) : Optional.empty();
                        default:
                            try {
                                return method.invoke(f.intel, args);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                    }
                });
        CodeFacts facts = (CodeFacts) Proxy.newProxyInstance(
                CodeFacts.class.getClassLoader(), new Class<?>[] {CodeFacts.class}, (proxy, method, args) -> {
                    if (method.getName().equals("snapshot")) {
                        @SuppressWarnings("unchecked")
                        Function<CodeFacts, Object> query = (Function<CodeFacts, Object>) args[0];
                        return query.apply((CodeFacts) proxy);
                    }
                    if (method.getName().equals("referenceAt")) {
                        int col = (Integer) args[3];
                        return col >= 9 && col <= 12 ? Optional.of(call) : Optional.empty();
                    }
                    try {
                        return method.invoke(f.facts, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });

        JsonNode after = f.ok(registry(f, intel, facts)
                .call(
                        f.scopeA,
                        "definition",
                        f.args().put("path", CONTROLLER).put("line", 5).put("col", 13)));

        assertThat(after.get("symbol").asString()).isEqualTo(size.value());
        assertThat(after.get("confidence").asString()).isEqualTo("dispatch");
        assertThat(after.get("note").asString()).contains("Declared outside the indexed source");
    }

    /**
     * Wave UXa review, F22-8: {@code tests_for} checks the interrupt in its loop over references, so a timed-out call
     * stops there and gives its reader back. Unpinned until now: the check could go with every test green.
     */
    @Test
    void testsForStopsInItsLoopOnceInterrupted() {
        NavFixture f = new NavFixture();
        int[] lookups = {0};
        List<dev.joao.skeptic.core.code.ReferenceFact> many = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            many.add(new dev.joao.skeptic.core.code.ReferenceFact(
                    dev.joao.skeptic.core.model.SymbolId.of("io.x.Caller" + i + "#call()"),
                    HELPER,
                    dev.joao.skeptic.core.code.ReferenceKind.CALL,
                    dev.joao.skeptic.core.model.RepoPath.of(CONTROLLER),
                    i + 1,
                    1,
                    i + 1,
                    5,
                    Confidence.RESOLVED));
        }
        CodeFacts facts = (CodeFacts) Proxy.newProxyInstance(
                CodeFacts.class.getClassLoader(), new Class<?>[] {CodeFacts.class}, (proxy, method, args) -> {
                    if (method.getName().equals("referencesTo") && args.length == 2) {
                        // The call's timeout passes as its references are read
                        Thread.currentThread().interrupt();
                        return many;
                    }
                    if (method.getName().equals("symbol")) {
                        lookups[0]++;
                    }
                    try {
                        return method.invoke(f.facts, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        dev.joao.skeptic.mcp.internal.nav.TestsForHandler handler =
                new dev.joao.skeptic.mcp.internal.nav.TestsForHandler(f.intel, facts, f.git, f.mapper);
        int before;
        try {
            before = lookups[0];
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> handler.execute(f.scopeA, f.symbolArgs(HELPER)))
                    .isInstanceOf(java.util.concurrent.CancellationException.class);
        } finally {
            Thread.interrupted();
        }
        assertThat(lookups[0] - before)
                .as("no reference was followed after the interrupt")
                .isLessThan(5);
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
