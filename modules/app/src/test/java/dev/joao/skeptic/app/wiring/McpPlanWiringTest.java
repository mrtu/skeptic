package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.mcp.McpJson;
import dev.joao.skeptic.app.mcp.RejectingProposalSink;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.StubPlanSource;
import dev.joao.skeptic.graph.GraphCodeIntel;
import dev.joao.skeptic.mcp.nav.NavTools;
import dev.joao.skeptic.mcp.plan.PlanTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * {@code McpWiring} serves {@code plan} and {@code unit} from the app's {@code PlanSource}, with the navigation tools
 * or without them, {@code overlay} only once an {@code OverlayQuery} bean exists, and none of the three without a
 * plan source.
 */
class McpPlanWiringTest {
    private static final InMemoryGit GIT = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("src/a/A.java", "class A {}\n"))
            .commit("head", List.of("base"), Map.of("src/a/A.java", "class A { void m() {} }\n"))
            .build());
    private static final CommitSha BASE = GIT.sha("base");
    private static final CommitSha HEAD = GIT.sha("head");
    private static final JobId JOB = JobId.of("01JF0000000000000000000000");
    private static final ReviewScope SCOPE = new ReviewScope(JOB, PrNumber.of(7), BASE, HEAD, Set.of());

    private final InMemoryCodeFacts facts = new InMemoryCodeFacts();
    private final StubPlanSource plans = new StubPlanSource()
            .put(new Plan(
                    PrNumber.of(7),
                    HEAD,
                    List.of(new ReviewUnit(
                            "U1",
                            1,
                            2.5,
                            "A#m",
                            List.of(SymbolId.of("a.A#m()")),
                            List.of(RepoPath.of("src/a/A.java")),
                            List.of(),
                            "{\"id\":\"U1\",\"hunks\":[]}")),
                    List.of(),
                    List.of()));

    private McpWiring.Ports ports(
            Optional<CodeIntel> intel,
            Optional<CodeFacts> code,
            boolean navigation,
            Optional<PlanTools.Sources> sources) {
        return new McpWiring.Ports(
                new InMemoryPrSnapshots(),
                new InMemoryFactsStore(),
                GIT,
                new InMemoryFindings(GIT, GIT, new UlidGenerator(new MutableClock())),
                GIT,
                new RejectingProposalSink(),
                intel.orElse(null),
                code.orElse(null),
                Optional.empty(),
                navigation,
                sources);
    }

    private PlanTools.Sources sources(Optional<OverlayQuery> overlay) {
        return PlanTools.Sources.of(plans, overlay, job -> job.equals(JOB) ? Optional.of("Check A") : Optional.empty());
    }

    @Test
    void thePlanToolsJoinTheNavigationTools() {
        ToolRegistry registry = McpWiring.tools(
                        ports(
                                Optional.of(new GraphCodeIntel(facts)),
                                Optional.of(facts),
                                true,
                                Optional.of(sources(Optional.empty()))),
                        new McpJson())
                .orElseThrow();

        assertThat(registry.listTools())
                .containsAll(NavTools.NAV_TOOLS)
                .contains("plan", "unit")
                .doesNotContain("overlay")
                .hasSize(12 + NavTools.NAV_TOOLS.size() + 2);
        JsonNode plan = registry.call(SCOPE, "plan", new McpJson().mapper().createObjectNode())
                .data()
                .orElseThrow();
        assertThat(plan.at("/units/0/id").asString()).isEqualTo("U1");
        assertThat(plan.get("userContext").asString()).isEqualTo("Check A");
    }

    @Test
    void thePlanToolsAreServedWithTheNavigationToolsOffOrWithoutTheCodeBeans() {
        for (McpWiring.Ports ports : List.of(
                ports(
                        Optional.of(new GraphCodeIntel(facts)),
                        Optional.of(facts),
                        false,
                        Optional.of(sources(Optional.empty()))),
                ports(Optional.empty(), Optional.empty(), true, Optional.of(sources(Optional.empty()))))) {
            ToolRegistry registry = McpWiring.tools(ports, new McpJson()).orElseThrow();

            assertThat(registry.listTools())
                    .doesNotContainAnyElementsOf(NavTools.NAV_TOOLS)
                    .contains("plan", "unit")
                    .hasSize(14);
            assertThat(registry.call(
                                    SCOPE,
                                    "unit",
                                    new McpJson().mapper().createObjectNode().put("id", "U1"))
                            .isSuccess())
                    .isTrue();
        }
    }

    @Test
    void theOverlayToolComesWithAnOverlay() {
        OverlayQuery overlay = new OverlayQuery() {
            @Override
            public Optional<CommitSha> overlayCommit() {
                return Optional.of(BASE);
            }

            @Override
            public Optional<String> moduleOf(RepoPath path) {
                return Optional.empty();
            }

            @Override
            public List<OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed) {
                return List.of();
            }

            @Override
            public List<OverlayNote> forModule(String module, CommitSha viewed) {
                return List.of(new OverlayNote(module, "flag", Optional.empty(), Optional.empty(), "slow", false));
            }
        };
        for (boolean navigation : List.of(true, false)) {
            ToolRegistry registry = McpWiring.tools(
                            ports(
                                    Optional.of(new GraphCodeIntel(facts)),
                                    Optional.of(facts),
                                    navigation,
                                    Optional.of(sources(Optional.of(overlay)))),
                            new McpJson())
                    .orElseThrow();

            assertThat(registry.listTools()).containsAll(PlanTools.TOOLS);
            assertThat(registry.call(
                                    SCOPE,
                                    "overlay",
                                    new McpJson().mapper().createObjectNode().put("module", "m"))
                            .data()
                            .orElseThrow()
                            .at("/flags/0/note")
                            .asString())
                    .isEqualTo("slow");
        }
    }

    @Test
    void withoutAPlanSourceNoneOfTheThreeIsServed() {
        assertThat(McpWiring.tools(
                                ports(
                                        Optional.of(new GraphCodeIntel(facts)),
                                        Optional.of(facts),
                                        true,
                                        Optional.empty()),
                                new McpJson())
                        .orElseThrow()
                        .listTools())
                .doesNotContainAnyElementsOf(PlanTools.TOOLS);
        assertThat(McpWiring.tools(ports(Optional.empty(), Optional.empty(), true, Optional.empty()), new McpJson())
                        .orElseThrow()
                        .listTools())
                .doesNotContainAnyElementsOf(PlanTools.TOOLS);
    }
}
