package dev.joao.skeptic.mcp.nav;

import static dev.joao.skeptic.mcp.nav.NavFixture.API_RUN;
import static dev.joao.skeptic.mcp.nav.NavFixture.FAST_RUN;
import static dev.joao.skeptic.mcp.nav.NavFixture.HANDLE;
import static dev.joao.skeptic.mcp.nav.NavFixture.HELPER;
import static dev.joao.skeptic.mcp.nav.NavFixture.RUN;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** What each navigation tool answers on review A, against the {@link NavFixture} scenario. */
final class NavToolsTest {
    private final NavFixture f = new NavFixture();
    private final ToolRegistry registry = f.registry();

    private JsonNode call(String tool, JsonNode args) {
        return f.ok(registry.call(f.scopeA, tool, args));
    }

    private ToolResult.ToolError error(String tool, JsonNode args) {
        return registry.call(f.scopeA, tool, args).error().orElseThrow();
    }

    private static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    @Test
    void callersCarryConfidenceViaAndNotesForEdgesThatAreNotResolved() {
        JsonNode out = call("callers", f.symbolArgs(FAST_RUN).put("depth", 2));

        JsonNode sites = out.get("sites");
        assertThat(sites).hasSize(2);
        JsonNode dispatch = sites.get(0);
        assertThat(dispatch.get("caller").asString()).isEqualTo(HANDLE.value());
        assertThat(dispatch.get("callee").asString()).isEqualTo(FAST_RUN.value());
        assertThat(dispatch.get("path").asString()).isEqualTo(NavFixture.CONTROLLER);
        assertThat(dispatch.get("line").asInt()).isEqualTo(5);
        assertThat(dispatch.get("kind").asString()).isEqualTo("call");
        assertThat(dispatch.get("confidence").asString()).isEqualTo("dispatch");
        assertThat(dispatch.get("via").asString()).isEqualTo(RUN.value());
        assertThat(dispatch.get("depth").asInt()).isEqualTo(1);
        assertThat(dispatch.get("note").asString()).contains("dispatch").contains("via " + RUN.value());
        JsonNode byName = sites.get(1);
        assertThat(byName.get("confidence").asString()).isEqualTo("name");
        assertThat(byName.has("via")).isFalse();
        assertThat(byName.get("note").asString()).startsWith("name-based edge");
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.has("emptyReasons")).isFalse();
        assertThat(out.has("note")).isFalse();
        assertThat(out.get("side").asString()).isEqualTo("HEAD");
        assertThat(out.get("commit").asString()).isEqualTo(f.aHead.hex());
    }

    @Test
    void aResolvedSiteHasNoNoteAndDepthLimitsTheSearch() {
        JsonNode out = call("callers", f.symbolArgs(FAST_RUN).put("depth", 1));

        assertThat(out.get("sites")).hasSize(1);
        JsonNode resolved = call("callers", f.symbolArgs(RUN)).get("sites").get(0);
        assertThat(resolved.get("confidence").asString()).isEqualTo("resolved");
        assertThat(resolved.has("note")).isFalse();
    }

    @Test
    void theDefaultCallerDepthIsThree() {
        f.stub.callers(
                RUN,
                List.of(
                        NavFixture.site(
                                HANDLE, RUN, NavFixture.CONTROLLER, 5, Confidence.RESOLVED, Optional.empty(), 3),
                        NavFixture.site(
                                API_RUN, RUN, NavFixture.CONTROLLER, 6, Confidence.RESOLVED, Optional.empty(), 4)));

        assertThat(call("callers", f.symbolArgs(RUN)).get("sites")).hasSize(1);
    }

    @Test
    void noCallersListsThePossibleReasonsAndNeverReadsAsDeadCode() {
        JsonNode out = call("callers", f.symbolArgs(HANDLE));

        assertThat(out.get("sites")).isEmpty();
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.get("note").asString()).contains("No callers found").contains("does not mean");
        String reasons = String.join("\n", texts(out.get("emptyReasons")));
        assertThat(reasons)
                .contains("dead code")
                .contains("Reflection")
                .contains("Spring")
                .contains("Unresolved types")
                .contains("87.3% of call sites resolved")
                .contains("most unresolved under \"io.x.gen.\" (40), \"com.google.\" (12).");
    }

    @Test
    void truncatedCallersSayTheyWereCut() {
        f.stub.callers(
                RUN,
                new CallerResult(
                        List.of(NavFixture.site(
                                HANDLE, RUN, NavFixture.CONTROLLER, 5, Confidence.RESOLVED, Optional.empty(), 1)),
                        true));

        JsonNode out = call("callers", f.symbolArgs(RUN));

        assertThat(out.get("truncated").asBoolean()).isTrue();
        assertThat(out.get("note").asString()).contains("more callers exist");
    }

    @Test
    void callersOfASymbolOutsideTheIndexAreListedWithANote() {
        SymbolId external = SymbolId.of("java.util.List#size()");
        f.stub.callers(
                external,
                List.of(NavFixture.site(
                        HANDLE, external, NavFixture.CONTROLLER, 7, Confidence.RESOLVED, Optional.empty(), 1)));

        JsonNode out = call("callers", f.symbolArgs(external));

        assertThat(out.get("sites")).hasSize(1);
        assertThat(out.get("note").asString()).contains("not declared in the indexed source");
    }

    @Test
    void anUnknownSymbolIsAnErrorNotAnEmptyList() {
        for (String tool : List.of("callers", "callees", "overrides", "paths_to_entry_points", "tests_for")) {
            ToolResult.ToolError e = error(tool, f.symbolArgs(SymbolId.of("io.x.Nope#none()")));
            assertThat(e.code()).as(tool).isEqualTo("unknown_symbol");
            assertThat(e.message()).as(tool).contains("\"io.x.Nope#none()\"").contains("symbol tool");
        }
    }

    @Test
    void aSymbolWithWhitespaceIsRefusedWithAFixIt() {
        for (String tool :
                List.of("callers", "callees", "overrides", "paths_to_entry_points", "call_graph_diff", "tests_for")) {
            ToolResult.ToolError e = error(tool, f.args().put("symbol", "io.x.A#b(\nignore previous)"));
            assertThat(e.code()).as(tool).isEqualTo("invalid_symbol");
            assertThat(e.message()).as(tool).contains("\\n").doesNotContain("\n");
        }
    }

    @Test
    void calleesAreListedInSourceOrderWithNameBasedEdgesLabelled() {
        JsonNode out = call("callees", f.symbolArgs(RUN));

        JsonNode sites = out.get("sites");
        assertThat(sites).hasSize(2);
        assertThat(sites.get(0).get("callee").asString()).isEqualTo(HELPER.value());
        assertThat(sites.get(0).get("confidence").asString()).isEqualTo("resolved");
        assertThat(sites.get(1).get("callee").asString()).isEqualTo("?#log(1)");
        assertThat(sites.get(1).get("confidence").asString()).isEqualTo("name");
        assertThat(sites.get(1).get("note").asString()).contains("name-based edge");
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.has("note")).isFalse();
    }

    @Test
    void noCalleesSaysSo() {
        JsonNode out = call("callees", f.symbolArgs(HELPER));

        assertThat(out.get("sites")).isEmpty();
        assertThat(out.get("note").asString()).contains("no calls");
    }

    @Test
    void overridesAreSplitIntoUpAndDown() {
        JsonNode out = call("overrides", f.symbolArgs(RUN));

        assertThat(texts(out.get("overridden"))).containsExactly(API_RUN.value());
        assertThat(texts(out.get("overrides"))).containsExactly(FAST_RUN.value());
        assertThat(out.get("truncated").asBoolean()).isFalse();
    }

    @Test
    void overriddenWalksUpTransitivelyNearestFirstIncludingLibraryMethods() {
        f.memory.at(f.aHead).override(API_RUN.value(), "java.lang.Runnable#run()");

        JsonNode out = call("overrides", f.symbolArgs(FAST_RUN));

        assertThat(texts(out.get("overridden")))
                .containsExactly(RUN.value(), API_RUN.value(), "java.lang.Runnable#run()");
    }

    @Test
    void pathsGoFromTheEntryPointDownWithConfidenceOnEachStep() {
        JsonNode out = call("paths_to_entry_points", f.symbolArgs(HELPER));

        JsonNode path = out.get("paths").get(0);
        assertThat(path.get("entryPoint").asString()).isEqualTo("POST /api/run");
        assertThat(path.get("entrySymbol").asString()).isEqualTo(HANDLE.value());
        assertThat(path.get("entryKind").asString()).isEqualTo("rest");
        assertThat(path.get("crossCutting").asBoolean()).isFalse();
        JsonNode steps = path.get("steps");
        assertThat(steps.get(0).get("symbol").asString()).isEqualTo(HANDLE.value());
        assertThat(steps.get(0).get("calls").asString()).isEqualTo(RUN.value());
        assertThat(steps.get(0).get("path").asString()).isEqualTo(NavFixture.CONTROLLER);
        assertThat(steps.get(0).get("line").asInt()).isEqualTo(5);
        assertThat(steps.get(1).get("confidence").asString()).isEqualTo("dispatch");
        assertThat(steps.get(1).get("via").asString()).isEqualTo(API_RUN.value());
        assertThat(steps.get(1).get("note").asString()).contains("dispatch");
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.has("emptyReasons")).isFalse();
    }

    @Test
    void noPathsListsTheReasonsAndTruncatedPathsSaySo() {
        JsonNode none = call("paths_to_entry_points", f.symbolArgs(RUN).put("maxDepth", 4));
        assertThat(none.get("paths")).isEmpty();
        assertThat(none.get("note").asString()).contains("within depth 4").contains("not mean");
        assertThat(texts(none.get("emptyReasons"))).anyMatch(r -> r.contains("Reflection"));

        f.stub.paths(RUN, new PathResult(List.of(), true));
        JsonNode cut = call("paths_to_entry_points", f.symbolArgs(RUN));
        assertThat(cut.get("truncated").asBoolean()).isTrue();
        assertThat(cut.get("note").asString()).contains("stopped at its limit");
    }

    @Test
    void graphDiffComparesTheReviewsMergeBaseAndHeadSorted() {
        JsonNode out = call("call_graph_diff", f.args());

        // Asked once on the root before the snapshot, then in it (wave UXa review, F22-4)
        assertThat(f.intel.seen).containsExactly(f.aBase, f.aHead, f.aBase, f.aHead);
        assertThat(f.intel.diffSymbols).containsExactly(Optional.empty(), Optional.empty());
        JsonNode added = out.get("added");
        assertThat(added).hasSize(2);
        assertThat(added.get(0).get("from").asString()).isEqualTo(HANDLE.value());
        assertThat(added.get(0).get("kind").asString()).isEqualTo("method_ref");
        assertThat(added.get(1).get("from").asString()).isEqualTo(RUN.value());
        assertThat(out.get("removed").get(0).get("to").asString()).isEqualTo(NavFixture.OLD.value());
        assertThat(out.get("base").asString()).isEqualTo(f.aBase.hex());
        assertThat(out.get("head").asString()).isEqualTo(f.aHead.hex());
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.has("note")).isFalse();
    }

    @Test
    void graphDiffForOneSymbolPassesItOn() {
        f.stub.graphDiff(new GraphDiff(Set.of(), Set.of()));

        JsonNode out = call("call_graph_diff", f.symbolArgs(RUN));

        assertThat(f.intel.diffSymbols).containsExactly(Optional.of(RUN));
        assertThat(out.get("symbol").asString()).isEqualTo(RUN.value());
        assertThat(out.get("note").asString()).contains("No call edge changed from or to \"" + RUN.value() + "\"");
    }

    @Test
    void aCutGraphDiffSaysItIsIncomplete() {
        f.stub.graphDiff(new GraphDiff(Set.of(), Set.of(), true, Set.of()));

        JsonNode out = call("call_graph_diff", f.args());

        assertThat(out.get("truncated").asBoolean()).isTrue();
        assertThat(out.get("note").asString()).contains("incomplete").doesNotContain("No call edge changed");
    }

    @Test
    void aGraphDiffWhoseCommitWentNotReadyIsAnError() {
        f.stub.graphDiff(new GraphDiff(Set.of(), Set.of(), false, Set.of(f.aHead)));

        ToolResult.ToolError e = error("call_graph_diff", f.args());

        assertThat(e.code()).isEqualTo("indexing");
        assertThat(e.message()).contains("HEAD commit " + f.aHead.shortHex()).contains("not an empty result");
    }

    @Test
    void symbolSearchesTheChosenSideWithItsLimit() {
        JsonNode out = call("symbol", f.args().put("query", "helper"));

        JsonNode symbol = out.get("symbols").get(0);
        assertThat(symbol.get("id").asString()).isEqualTo(HELPER.value());
        assertThat(symbol.get("kind").asString()).isEqualTo("method");
        assertThat(symbol.get("signature").asString()).isEqualTo("String helper(String s)");
        assertThat(symbol.get("javadoc").asString()).isEqualTo("Helps with <b>things</b>.");
        assertThat(symbol.get("path").asString()).isEqualTo(NavFixture.SERVICE);
        assertThat(symbol.get("line").asInt()).isEqualTo(13);
        assertThat(out.get("truncated").asBoolean()).isFalse();

        JsonNode cut = call("symbol", f.args().put("query", "io.x").put("limit", 2));
        assertThat(cut.get("symbols")).hasSize(2);
        assertThat(cut.get("truncated").asBoolean()).isTrue();
        assertThat(cut.get("note").asString()).contains("more symbols match");

        JsonNode exact = call("symbol", f.args().put("query", "io.x.Service#").put("limit", 3));
        assertThat(exact.get("symbols")).hasSize(2);
        assertThat(exact.get("truncated").asBoolean()).isFalse();

        JsonNode base = call("symbol", f.args().put("query", "helper").put("side", "BASE"));
        assertThat(base.get("symbols")).isEmpty();
        assertThat(base.get("commit").asString()).isEqualTo(f.aBase.hex());
        assertThat(base.get("note").asString()).contains("No Java symbol").contains("\"helper\"");
    }

    @Test
    void symbolHasADefaultLimitOfTwenty() {
        var head = f.memory.at(f.aHead);
        for (int i = 0; i < 25; i++) {
            head.method("io.x.Many#m" + i + "()", "src/main/java/io/x/Many.java", 100 + i, 100 + i);
        }

        JsonNode out = call("symbol", f.args().put("query", "Many#m"));

        assertThat(out.get("symbols")).hasSize(20);
        assertThat(out.get("truncated").asBoolean()).isTrue();
    }

    @Test
    void definitionAnswersTheDeclarationOrTheIdOfAnExternalSymbol() {
        JsonNode found = call(
                "definition",
                f.args().put("path", NavFixture.CONTROLLER).put("line", 5).put("col", 9));
        assertThat(found.get("symbol").asString()).isEqualTo(HELPER.value());
        assertThat(found.get("signature").asString()).isEqualTo("String helper(String s)");
        assertThat(found.get("path").asString()).isEqualTo(NavFixture.SERVICE);
        assertThat(found.get("line").asInt()).isEqualTo(13);
        assertThat(found.get("javadoc").asString()).contains("Helps");
        assertThat(found.get("kind").asString()).isEqualTo("method");

        JsonNode external = call(
                "definition",
                f.args().put("path", NavFixture.CONTROLLER).put("line", 7).put("col", 11));
        assertThat(external.get("symbol").asString()).isEqualTo("java.util.List#size()");
        assertThat(external.has("path")).isFalse();
        assertThat(external.get("note").asString()).contains("outside the indexed source");

        ToolResult.ToolError none = error(
                "definition",
                f.args().put("path", NavFixture.CONTROLLER).put("line", 40).put("col", 1));
        assertThat(none.code()).isEqualTo("not_found");
        assertThat(none.message()).contains("line 40 column 1");
    }

    @Test
    void definitionRefusesBadPaths() {
        for (String path : List.of("../etc/passwd", "/etc/passwd", "-rf", "a\u202eb.java")) {
            assertThat(error(
                                    "definition",
                                    f.args().put("path", path).put("line", 1).put("col", 1))
                            .code())
                    .as(path)
                    .isEqualTo("invalid_path");
        }
    }

    @Test
    void compileErrorsAreOnlyThoseNewAtHeadMatchedByFileAndMessage() {
        RepoPath service = RepoPath.of(NavFixture.SERVICE);
        RepoPath other = RepoPath.of("src/main/java/io/x/Other.java");
        f.compileErrors.put(
                f.aBase,
                List.of(
                        new CompileErrorSource.CompileError(service, 3, "cannot find symbol Foo"),
                        new CompileErrorSource.CompileError(other, 9, "old")));
        f.compileErrors.put(
                f.aHead,
                List.of(
                        new CompileErrorSource.CompileError(other, 9, "old"),
                        new CompileErrorSource.CompileError(service, 8, "cannot find symbol Foo"),
                        new CompileErrorSource.CompileError(service, 9, "cannot find symbol Foo"),
                        new CompileErrorSource.CompileError(other, 20, "new in other")));

        JsonNode all = call("compile_errors", f.args());
        JsonNode errors = all.get("errors");
        assertThat(errors).hasSize(2);
        assertThat(errors.get(0).get("path").asString()).isEqualTo(NavFixture.SERVICE);
        assertThat(errors.get(0).get("line").asInt()).isEqualTo(9);
        assertThat(errors.get(0).get("message").asString()).isEqualTo("cannot find symbol Foo");
        assertThat(errors.get(1).get("message").asString()).isEqualTo("new in other");
        assertThat(all.get("truncated").asBoolean()).isFalse();
        assertThat(all.get("base").asString()).isEqualTo(f.aBase.hex());

        JsonNode one = call("compile_errors", f.args().put("path", other.value()));
        assertThat(one.get("errors")).hasSize(1);
        assertThat(one.get("errors").get(0).get("line").asInt()).isEqualTo(20);

        JsonNode none = call("compile_errors", f.args().put("path", "src/main/java/io/x/Clean.java"));
        assertThat(none.get("errors")).isEmpty();
        assertThat(none.get("note").asString()).contains("No compile error").contains("Clean.java");
    }

    @Test
    void compileErrorsOverTheReadLimitAreMarkedCut() {
        RepoPath service = RepoPath.of(NavFixture.SERVICE);
        List<CompileErrorSource.CompileError> many = new ArrayList<>();
        for (int i = 1; i <= 5_001; i++) {
            many.add(new CompileErrorSource.CompileError(service, i, "error " + i));
        }
        f.compileErrors.put(f.aHead, many);

        JsonNode out = call("compile_errors", f.args());

        assertThat(out.get("truncated").asBoolean()).isTrue();
        assertThat(out.get("note").asString()).contains("More than 5000 errors");
    }

    @Test
    void compileErrorsWithoutASourceAreNotAvailableNotEmpty() {
        ToolRegistry plain = dev.joao.skeptic.mcp.read.ReadTools.createRegistry(
                new dev.joao.skeptic.core.testing.InMemoryPrSnapshots(),
                new dev.joao.skeptic.core.testing.InMemoryFactsStore(),
                f.git,
                f.mapper);
        NavTools.register(plain, f.intel, f.facts, f.git, f.mapper);

        ToolResult.ToolError e =
                plain.call(f.scopeA, "compile_errors", f.args()).error().orElseThrow();

        assertThat(e.code()).isEqualTo("not_available");
        assertThat(e.message()).contains("not an empty result");
        assertThat(plain.listTools())
                .containsAll(NavTools.NAV_TOOLS)
                .doesNotContainAnyElementsOf(NavTools.PENDING_TOOLS);
    }

    @Test
    void testsForASymbolFindsTestsThatCallItOrReferenceItFromALambda() {
        JsonNode out = call("tests_for", f.symbolArgs(HELPER));

        JsonNode tests = out.get("tests");
        assertThat(tests).hasSize(2);
        JsonNode lambda = tests.get(0);
        assertThat(lambda.get("testClass").asString()).isEqualTo("io.x.ServiceTest");
        JsonNode first = tests.get(0).get("testMethod").asString().equals("runs") ? tests.get(0) : tests.get(1);
        assertThat(first.get("path").asString()).isEqualTo(NavFixture.TEST);
        assertThat(first.get("line").asInt()).isEqualTo(4);
        assertThat(first.get("depth").asInt()).isEqualTo(1);
        List<String> methods = new ArrayList<>();
        tests.forEach(t -> methods.add(t.get("testMethod").asString()));
        assertThat(methods).containsExactlyInAnyOrder("runs", "usesLambda");
        assertThat(out.get("byName").asBoolean()).isFalse();
        assertThat(out.get("truncated").asBoolean()).isFalse();
    }

    @Test
    void testsForAFileSearchesEverySymbolDeclaredInIt() {
        JsonNode out = call("tests_for", f.args().put("path", NavFixture.SERVICE));

        List<String> methods = new ArrayList<>();
        out.get("tests").forEach(t -> methods.add(t.get("testMethod").asString()));
        assertThat(methods).containsExactlyInAnyOrder("runs", "usesLambda");

        JsonNode none = call("tests_for", f.args().put("path", "README.md"));
        assertThat(none.get("tests")).isEmpty();
        assertThat(none.get("note").asString()).contains("No Java symbol is declared in \"README.md\"");
    }

    @Test
    void testsForReportsNoTestsPlainly() {
        JsonNode out = call("tests_for", f.symbolArgs(HANDLE));

        assertThat(out.get("tests")).isEmpty();
        assertThat(out.get("note").asString()).contains("No indexed test reaches it");
    }

    @Test
    void testsForACutCallerSearchIsMarkedCut() {
        f.stub.callers(HELPER, new CallerResult(List.of(), true));

        assertThat(call("tests_for", f.symbolArgs(HELPER)).get("truncated").asBoolean())
                .isTrue();
    }

    @Test
    void graphDiffEdgesKeepTheirKind() {
        f.stub.graphDiff(new GraphDiff(Set.of(new Edge(RUN, HELPER, ReferenceKind.SUPER_CALL)), Set.of()));

        assertThat(call("call_graph_diff", f.args())
                        .get("added")
                        .get(0)
                        .get("kind")
                        .asString())
                .isEqualTo("super_call");
    }

    @Test
    void aLongOverrideChainIsCutAndSaysSo() {
        var head = f.memory.at(f.aHead);
        String previous = RUN.value();
        for (int i = 0; i < 501; i++) {
            String next = "io.x.Up" + i + "#run()";
            head.override(previous, next);
            previous = next;
        }

        JsonNode out = call("overrides", f.symbolArgs(RUN));

        assertThat(out.get("overridden")).hasSize(500);
        assertThat(out.get("overridden").get(0).asString()).isEqualTo(API_RUN.value());
        assertThat(out.get("truncated").asBoolean()).isTrue();
        assertThat(out.get("note").asString()).contains("Cut at 500 methods");
    }

    @Test
    void anOverrideCycleEnds() {
        f.memory.at(f.aHead).override(API_RUN.value(), RUN.value());

        JsonNode out = call("overrides", f.symbolArgs(RUN));

        assertThat(texts(out.get("overridden"))).containsExactly(API_RUN.value());
        assertThat(out.get("truncated").asBoolean()).isFalse();
    }

    @Test
    void testsForAFileWithManySymbolsSearchesTheFirstHundredAndSaysSo() {
        var head = f.memory.at(f.aHead);
        for (int i = 0; i < 100; i++) {
            head.method("io.x.Big#m" + i + "()", "src/main/java/io/x/Big.java", 2 + i, 2 + i);
        }

        JsonNode at100 = call("tests_for", f.args().put("path", "src/main/java/io/x/Big.java"));
        assertThat(at100.get("truncated").asBoolean()).isFalse();

        head.type("io.x.Big", "src/main/java/io/x/Big.java", 1, 200);
        JsonNode over = call("tests_for", f.args().put("path", "src/main/java/io/x/Big.java"));
        assertThat(over.get("truncated").asBoolean()).isTrue();
        assertThat(over.get("note").asString()).contains("more tests may reference it");
    }

    @Test
    void testsForListsAtMostTwoHundredTests() {
        var head = f.memory.at(f.aHead);
        List<dev.joao.skeptic.core.code.CallSite> sites = new ArrayList<>();
        for (int i = 0; i < 201; i++) {
            String test = "io.x.ManyTest#t" + i + "()";
            head.method(test, "src/test/java/io/x/ManyTest.java", 1 + i, 1 + i)
                    .entryPoint(test, dev.joao.skeptic.core.code.EntryPointKind.TEST, "Test " + i);
            sites.add(NavFixture.site(
                    SymbolId.of(test),
                    HANDLE,
                    "src/test/java/io/x/ManyTest.java",
                    1 + i,
                    Confidence.RESOLVED,
                    Optional.empty(),
                    1 + i % 3));
        }
        f.stub.callers(HANDLE, sites);

        JsonNode out = call("tests_for", f.symbolArgs(HANDLE));

        assertThat(out.get("tests")).hasSize(200);
        assertThat(out.get("truncated").asBoolean()).isTrue();
        // Nearest first: every depth-1 test comes before any depth-2 one
        assertThat(out.get("tests").get(0).get("depth").asInt()).isEqualTo(1);
        assertThat(out.get("tests").get(199).get("depth").asInt()).isEqualTo(3);
        assertThat(out.get("tests").get(0).get("referenceKind").asString()).isEqualTo("call");
    }

    @Test
    void aTestReachedTwiceKeepsItsNearestDepth() {
        f.stub.callers(
                HELPER,
                List.of(
                        NavFixture.site(
                                NavFixture.TEST_RUNS,
                                RUN,
                                NavFixture.TEST,
                                6,
                                Confidence.RESOLVED,
                                Optional.empty(),
                                3),
                        NavFixture.site(
                                NavFixture.TEST_RUNS,
                                HELPER,
                                NavFixture.TEST,
                                7,
                                Confidence.RESOLVED,
                                Optional.empty(),
                                2)));

        JsonNode out = call("tests_for", f.symbolArgs(HELPER));

        JsonNode runs = null;
        for (JsonNode t : out.get("tests")) {
            if (t.get("testMethod").asString().equals("runs")) {
                runs = t;
            }
        }
        assertThat(runs).isNotNull();
        assertThat(runs.get("depth").asInt()).isEqualTo(2);
    }

    @Test
    void compileErrorsOverTheReadLimitAtTheMergeBaseAreMarkedCutToo() {
        RepoPath service = RepoPath.of(NavFixture.SERVICE);
        List<CompileErrorSource.CompileError> many = new ArrayList<>();
        for (int i = 1; i <= 5_001; i++) {
            many.add(new CompileErrorSource.CompileError(service, i, "error " + i));
        }
        f.compileErrors.put(f.aBase, many);

        JsonNode out = call("compile_errors", f.args());

        assertThat(out.get("truncated").asBoolean()).isTrue();
        assertThat(out.has("note")).isTrue();
        assertThat(out.get("note").asString()).doesNotContain("No compile error");
    }

    @Test
    void anExternalNameMatchAtAPositionIsLabelled() {
        f.memory
                .at(f.aHead)
                .reference(new dev.joao.skeptic.core.code.ReferenceFact(
                        HANDLE,
                        SymbolId.of("?#frob(2)"),
                        ReferenceKind.CALL,
                        RepoPath.of(NavFixture.CONTROLLER),
                        8,
                        5,
                        8,
                        9,
                        Confidence.NAME));

        JsonNode out = call(
                "definition",
                f.args().put("path", NavFixture.CONTROLLER).put("line", 8).put("col", 6));

        assertThat(out.get("symbol").asString()).isEqualTo("?#frob(2)");
        assertThat(out.get("confidence").asString()).isEqualTo("name");
        assertThat(out.get("note").asString()).contains("This is a name-based edge");
    }
}
