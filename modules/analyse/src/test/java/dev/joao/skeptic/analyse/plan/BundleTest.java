package dev.joao.skeptic.analyse.plan;

import static dev.joao.skeptic.analyse.impact.PrFixture.site;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.impact.PrFixture;
import dev.joao.skeptic.analyse.internal.plan.Bundles;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.ReviewUnit;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Unit bundles: the {@code unit} MCP output's shape, change kinds per symbol, and the size cap. */
class BundleTest {
    @Test
    void everyBundleOfTheFixturePlanValidatesAgainstTheUnitOutputSchema() throws Exception {
        JsonNode schema = MiniSchema.output("unit");
        for (ReviewUnit unit : SavePerOrgPr.plan().plan().units()) {
            JsonNode bundle = MiniSchema.MAPPER.readTree(unit.bundleJson());
            assertThat(MiniSchema.errors(schema, bundle)).as(unit.id()).isEmpty();
            assertThat(bundle.get("id").asString()).isEqualTo(unit.id());
        }
    }

    @Test
    void theSchemaCheckCatchesAWrongShape() throws Exception {
        JsonNode schema = MiniSchema.output("unit");
        assertThat(MiniSchema.errors(schema, MiniSchema.MAPPER.readTree("{\"id\": \"U1\"}")))
                .containsExactly("$: missing hunks");
        assertThat(MiniSchema.errors(schema, MiniSchema.MAPPER.readTree("{\"id\": 1, \"hunks\": []}")))
                .singleElement()
                .asString()
                .startsWith("$.id: not string");
    }

    @Test
    void theStoriesValidateAgainstThePlanOutputSchema() throws Exception {
        JsonNode plan = MiniSchema.output("plan").get("properties");
        JsonNode json =
                MiniSchema.MAPPER.readTree(Goldens.json(SavePerOrgPr.plan().plan()));
        assertThat(MiniSchema.errors(plan.get("stories"), json.get("stories"))).isEmpty();
        assertThat(MiniSchema.errors(plan.get("verdicts"), json.get("verdicts")))
                .isEmpty();
        assertThat(MiniSchema.errors(plan.get("pendingDecisions"), json.get("pendingDecisions")))
                .isEmpty();
    }

    @Test
    void aBundleCarriesTheChangeKindsOfEachSymbolAndItsCoverage() throws Exception {
        PlanReport report = SavePerOrgPr.plan();
        JsonNode bundle = MiniSchema.MAPPER.readTree(
                Plans.unitOf(report, SavePerOrgPr.SS).unit().bundleJson());

        assertThat(bundle.get("changeKinds").get(SavePerOrgPr.SS).toString()).isEqualTo("[\"body\",\"signature\"]");
        assertThat(bundle.get("changeKinds").get(SavePerOrgPr.SR).toString()).isEqualTo("[\"added\"]");
        assertThat(bundle.get("coverage").get("callers").asString()).isEqualTo("COMPLETE");
        assertThat(bundle.get("tests").toString()).contains("Test ExperimentServiceTest#savesWithOrg");
        assertThat(bundle.get("overlay").get("notes").get(0).get("text").asString())
                .isEqualTo("save checks that the experiment belongs to the caller's org");
        assertThat(bundle.get("standards").get("claudeMd").toString()).isEqualTo("[\"CLAUDE.md\"]");
        assertThat(bundle.get("enclosing").asString()).contains("requireOrg(e, org);");
        assertThat(bundle.get("cut").size()).isZero();
    }

    @Test
    void aDispatchCallerKeepsItsViaInTheBundle() throws Exception {
        JsonNode bundle = MiniSchema.MAPPER.readTree(
                Plans.unitOf(SavePerOrgPr.plan(), SavePerOrgPr.DI).unit().bundleJson());
        JsonNode first = bundle.get("callers").get(0);
        assertThat(first.get("confidence").asString()).isEqualTo("DISPATCH");
        assertThat(first.get("via").asString()).isEqualTo(SavePerOrgPr.STORE);
    }

    @Test
    void aHugeUnitIsCutUnderTheCapAndSaysWhat() throws Exception {
        String path = "src/main/java/a/service/Big.java";
        StringBuilder base = new StringBuilder("class Big {\n    void big() {\n");
        StringBuilder head = new StringBuilder("class Big {\n    void big() {\n");
        for (int i = 0; i < 4_000; i++) {
            base.append("        call(")
                    .append(i)
                    .append(", \"")
                    .append("x".repeat(60))
                    .append("\");\n");
            head.append("        call(")
                    .append(i)
                    .append(", \"")
                    .append("y".repeat(60))
                    .append("\");\n");
        }
        base.append("    }\n}\n");
        head.append("    }\n}\n");
        PrFixture pr = new PrFixture(Map.of(path, base.toString()), Map.of(path, head.toString()))
                .ready()
                .modified(SymbolKind.METHOD, "a.Big#big()", path, "void big()", ChangeKind.BODY);
        List<CallSite> callers = new ArrayList<>();
        for (int i = 0; i < 3_000; i++) {
            callers.add(site("a.C" + i + "#c()", "a.Big#big()", path, 1, 1));
        }
        pr.intel.callers(SymbolId.of("a.Big#big()"), callers);

        String json = Plans.build(pr).plan().units().getFirst().bundleJson();
        JsonNode bundle = MiniSchema.MAPPER.readTree(json);

        assertThat(json.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(Bundles.MAX_BYTES);
        assertThat(bundle.get("cut").toString()).contains("callers").contains("of 3000 kept");
        assertThat(MiniSchema.errors(MiniSchema.output("unit"), bundle)).isEmpty();
        assertThat(bundle.get("changeKinds").get("a.Big#big()").toString()).isEqualTo("[\"body\"]");
    }
}
