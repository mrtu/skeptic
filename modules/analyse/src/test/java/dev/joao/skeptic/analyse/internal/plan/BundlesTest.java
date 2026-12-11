package dev.joao.skeptic.analyse.internal.plan;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.impact.ImpactAnalyser;
import dev.joao.skeptic.analyse.impact.ImpactReport;
import dev.joao.skeptic.analyse.impact.PrFixture;
import dev.joao.skeptic.analyse.plan.RiskBreakdown;
import dev.joao.skeptic.core.code.SymbolKind;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The bundle cap: tighter limits one after another, then the id alone. */
class BundlesTest {
    static final JsonMapper MAPPER = JsonMapper.builder().build();
    static final String P = "src/main/java/a/service/Svc.java";

    static Units.Draft draft(PrFixture pr) {
        ImpactReport impact = new ImpactAnalyser().analyse(pr.changes(), pr.facts, pr.intel, Optional.empty());
        return Units.group(pr.changes(), impact, List.of()).units().getFirst();
    }

    static PrFixture pr(int lines) {
        StringBuilder base = new StringBuilder("class Svc {\n    void work() {\n");
        StringBuilder head = new StringBuilder("class Svc {\n    void work() {\n");
        for (int i = 0; i < lines; i++) {
            base.append("        a(").append(i).append(");\n");
            head.append("        b(").append(i).append(");\n");
        }
        return new PrFixture(Map.of(P, base + "    }\n}\n"), Map.of(P, head + "    }\n}\n"))
                .ready()
                .modified(SymbolKind.METHOD, "a.Svc#work()", P, "void work()", ChangeKind.BODY);
    }

    static String bundle(PrFixture pr, int cap) {
        return Bundles.of(
                "U1",
                draft(pr),
                new RiskBreakdown(1, 0, 0, 0, 0, 0),
                new Bundles.Context(pr.changes(), pr.diff(), pr.git),
                cap);
    }

    @Test
    void aSmallUnitIsWhole() throws Exception {
        JsonNode b = MAPPER.readTree(bundle(pr(3), Bundles.MAX_BYTES));
        assertThat(b.get("cut").size()).isZero();
        assertThat(b.get("hunks").get(0).get("lines").size()).isGreaterThanOrEqualTo(6);
        assertThat(b.get("enclosing").asString()).startsWith("// " + P + ":2-6\n    void work() {");
    }

    @Test
    void eachStepCutsMoreAndStaysUnderTheCap() throws Exception {
        PrFixture pr = pr(500);
        int previous = Integer.MAX_VALUE;
        for (int cap : List.of(Bundles.MAX_BYTES, 20_000, 8_000, 3_000, 1_500, 200)) {
            String json = bundle(pr, cap);
            int size = json.getBytes(StandardCharsets.UTF_8).length;
            assertThat(size).as("cap " + cap).isLessThanOrEqualTo(cap).isLessThanOrEqualTo(previous);
            JsonNode b = MAPPER.readTree(json);
            assertThat(b.get("id").asString()).isEqualTo("U1");
            assertThat(b.has("hunks")).isTrue();
            assertThat(b.get("cut").size()).as("cap " + cap).isPositive();
            previous = size;
        }
    }

    @Test
    void theLastResortIsTheIdAndWhy() throws Exception {
        JsonNode b = MAPPER.readTree(bundle(pr(500), 200));
        assertThat(b.get("hunks").size()).isZero();
        assertThat(b.get("cut").get(0).asString()).contains("over 200 bytes");
    }

    @Test
    void enclosingCodeIsCutBeforeItIsDropped() throws Exception {
        PrFixture pr = pr(500);
        JsonNode looser = MAPPER.readTree(bundle(pr, 20_000));
        assertThat(looser.get("cut").toString()).contains("enclosing lines");
        JsonNode tighter = MAPPER.readTree(bundle(pr, 3_000));
        assertThat(tighter.has("enclosing")).isFalse();
        assertThat(tighter.get("cut").toString()).contains("enclosing: ");
        assertThat(Bundles.STEPS).hasSizeGreaterThan(4);
    }
}
