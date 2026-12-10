package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.mcp.McpJson;
import dev.joao.skeptic.app.mcp.RejectingProposalSink;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.CompileErrorSource;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.graph.GraphCodeIntel;
import dev.joao.skeptic.mcp.nav.NavTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code McpWiring} registers MCP-3's navigation tools over the code intelligence beans, with the compile errors of
 * the index, and leaves {@code plan}, {@code unit} and {@code overlay} out. Without the code beans the read and submit
 * tools are served alone.
 */
class McpNavigationWiringTest {

    private static final InMemoryGit GIT = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("src/a/A.java", "class A {}\n"))
            .commit("head", List.of("base"), Map.of("src/a/A.java", "class A { int x = \"\"; }\n"))
            .build());
    private static final CommitSha BASE = GIT.sha("base");
    private static final CommitSha HEAD = GIT.sha("head");
    private static final ReviewScope SCOPE =
            new ReviewScope(JobId.of("01JF0000000000000000000000"), PrNumber.of(7), BASE, HEAD, Set.of());
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final InMemoryCodeFacts facts = new InMemoryCodeFacts();

    McpNavigationWiringTest() {
        for (CommitSha commit : List.of(BASE, HEAD)) {
            facts.at(commit)
                    .type("a.A", "src/a/A.java", 1, 1)
                    .method("a.A#m()", "src/a/A.java", 1, 1)
                    .method("a.A#n()", "src/a/A.java", 1, 1)
                    .call("a.A#n()", "a.A#m()", "src/a/A.java", 1);
        }
    }

    private McpWiring.Ports ports(
            Optional<CodeIntel> intel, Optional<CodeFacts> code, Optional<CompileErrorSource> errors) {
        return new McpWiring.Ports(
                new InMemoryPrSnapshots(),
                new InMemoryFactsStore(),
                GIT,
                new InMemoryFindings(GIT, GIT, new UlidGenerator(new MutableClock())),
                GIT,
                new RejectingProposalSink(),
                intel.orElse(null),
                code.orElse(null),
                errors.map(McpNavigationWiringTest::asToolSource));
    }

    /**
     * The {@code core.code} port as {@code McpWiring.Ports} still takes it (the {@code mcp.nav} form, FIX-18), with
     * the path passed through rather than filtered from every error.
     */
    private static dev.joao.skeptic.mcp.nav.CompileErrorSource asToolSource(CompileErrorSource source) {
        return new dev.joao.skeptic.mcp.nav.CompileErrorSource() {
            @Override
            public List<CompileError> errors(CommitSha commit, int limit) {
                return source.errors(commit, Optional.empty(), limit);
            }

            @Override
            public List<CompileError> errors(CommitSha commit, Optional<RepoPath> path, int limit) {
                return source.errors(commit, path, limit);
            }
        };
    }

    @Test
    void theNavigationToolsJoinTheReadAndSubmitTools() {
        ToolRegistry registry = McpWiring.tools(
                        ports(Optional.of(new GraphCodeIntel(facts)), Optional.of(facts), Optional.empty()),
                        new McpJson())
                .orElseThrow();

        assertThat(registry.listTools())
                .containsAll(NavTools.NAV_TOOLS)
                .doesNotContainAnyElementsOf(NavTools.PENDING_TOOLS)
                .contains("facts", "source", "submit_finding")
                .hasSize(12 + NavTools.NAV_TOOLS.size());
    }

    @Test
    void theToolsReadTheCodeBeansAtTheReviewsCommits() {
        List<Optional<RepoPath>> asked = new java.util.ArrayList<>();
        CompileErrorSource errors = (commit, path, limit) -> {
            asked.add(path);
            return commit.equals(HEAD)
                    ? List.of(new CompileErrorSource.CompileError(RepoPath.of("src/a/A.java"), 1, "incompatible types"))
                    : List.of();
        };
        ToolRegistry registry = McpWiring.tools(
                        ports(Optional.of(new GraphCodeIntel(facts)), Optional.of(facts), Optional.of(errors)),
                        new McpJson())
                .orElseThrow();

        JsonNode callers = success(registry.call(SCOPE, "callers", args("{\"symbol\":\"a.A#m()\"}")));
        assertThat(callers.get("commit").asString()).isEqualTo(HEAD.hex());
        assertThat(callers.get("sites").get(0).get("caller").asString()).isEqualTo("a.A#n()");

        JsonNode compile = success(registry.call(SCOPE, "compile_errors", args("{}")));
        assertThat(compile.get("errors")).hasSize(1);
        assertThat(compile.get("errors").get(0).get("message").asString()).isEqualTo("incompatible types");
        success(registry.call(SCOPE, "compile_errors", args("{\"path\":\"src/a/A.java\"}")));
        assertThat(asked)
                .as("the path reaches the port")
                .containsOnly(Optional.empty(), Optional.of(RepoPath.of("src/a/A.java")))
                .endsWith(Optional.of(RepoPath.of("src/a/A.java")));
    }

    @Test
    void withoutTheIndexsCompileErrorsTheToolSaysSo() {
        ToolRegistry registry = McpWiring.tools(
                        ports(Optional.of(new GraphCodeIntel(facts)), Optional.of(facts), Optional.empty()),
                        new McpJson())
                .orElseThrow();

        assertThat(registry.call(SCOPE, "compile_errors", args("{}")))
                .isInstanceOfSatisfying(
                        ToolResult.ToolError.class, e -> assertThat(e.code()).isEqualTo("not_available"));
    }

    @Test
    void withoutTheCodeBeansOnlyTheReadAndSubmitToolsAreServed() {
        for (McpWiring.Ports ports : List.of(
                ports(Optional.empty(), Optional.of(facts), Optional.empty()),
                ports(Optional.of(new GraphCodeIntel(facts)), Optional.empty(), Optional.empty()))) {
            Set<String> tools =
                    McpWiring.tools(ports, new McpJson()).orElseThrow().listTools();
            assertThat(tools).hasSize(12).doesNotContainAnyElementsOf(NavTools.NAV_TOOLS);
        }
    }

    private static SkepticProperties withFeatures(Map<String, Boolean> features) {
        java.nio.file.Path tmp = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"));
        return new SkepticProperties(
                tmp,
                tmp.resolve("runs"),
                tmp.resolve("skill"),
                tmp.resolve("corpus"),
                tmp.resolve("netspring"),
                java.math.BigDecimal.ONE,
                features,
                new SkepticProperties.Security("default-src 'self'"));
    }

    private McpWiring.Ports ports(boolean navigation) {
        McpWiring.Ports with = ports(Optional.of(new GraphCodeIntel(facts)), Optional.of(facts), Optional.empty());
        return new McpWiring.Ports(
                with.snapshots(),
                with.facts(),
                with.git(),
                with.submissions(),
                with.diffs(),
                with.proposals(),
                with.intel(),
                with.code(),
                with.compileErrors(),
                navigation);
    }

    /** {@code skeptic.features.navigation: false} turns the nine tools off, though the code beans exist (APP4-6). */
    @Test
    void theNavigationFlagOffServesNoNavigationTool() {
        Set<String> tools =
                McpWiring.tools(ports(false), new McpJson()).orElseThrow().listTools();

        assertThat(tools).hasSize(12).doesNotContainAnyElementsOf(NavTools.NAV_TOOLS);
        assertThat(McpWiring.tools(ports(true), new McpJson()).orElseThrow().listTools())
                .containsAll(NavTools.NAV_TOOLS);
    }

    /**
     * Wave M3b review, NX-2: absent, the default {@code features: {}} ships, the nine tools were served (not
     * {@code false}) and the addendum did not name them (not {@code true}). One predicate decides both: absent is on.
     */
    @Test
    void withTheFlagAbsentTheToolsAreServedAndTheAddendumNamesThem() {
        SkepticProperties none = withFeatures(Map.of());

        assertThat(McpWiring.navigation(none)).as("served").isTrue();
        assertThat(ReviewWiring.featureKeys(none)).as("named in the addendum").contains("navigation");
        assertThat(ReviewWiring.featureKeys(none)).doesNotContain("impact", "overlay");
    }

    /**
     * The flag the tools are served by is the one the addendum names them by ({@code ReviewWiring.featureKeys}): on,
     * both have them, off, neither.
     */
    @Test
    void theServedToolsAndTheAddendumsFeatureKeysAgree() {
        for (boolean on : List.of(true, false)) {
            SkepticProperties properties = withFeatures(Map.of("navigation", on));

            assertThat(McpWiring.navigation(properties))
                    .as("served, navigation=" + on)
                    .isEqualTo(on);
            assertThat(ReviewWiring.featureKeys(properties).contains("navigation"))
                    .as("named in the addendum, navigation=" + on)
                    .isEqualTo(on);
        }
    }

    @Test
    void theMcpPortsBeanCarriesTheFlag() {
        McpWiring wiring = new McpWiring();
        McpWiring.Ports off = wiring.mcpPorts(
                withFeatures(Map.of("navigation", false)),
                Optional.of(new InMemoryPrSnapshots()),
                Optional.of(new InMemoryFactsStore()),
                Optional.of(GIT),
                Optional.of(new InMemoryFindings(GIT, GIT, new UlidGenerator(new MutableClock()))),
                Optional.of(GIT),
                Optional.empty(),
                Optional.of(new GraphCodeIntel(facts)),
                Optional.of(facts),
                Optional.empty());

        assertThat(off.navigation()).isFalse();
        assertThat(McpWiring.tools(off, new McpJson()).orElseThrow().listTools())
                .doesNotContainAnyElementsOf(NavTools.NAV_TOOLS);
    }

    private static JsonNode args(String json) {
        return JSON.readTree(json);
    }

    private static JsonNode success(ToolResult result) {
        assertThat(result).isInstanceOf(ToolResult.Success.class);
        return ((ToolResult.Success) result).result();
    }
}
