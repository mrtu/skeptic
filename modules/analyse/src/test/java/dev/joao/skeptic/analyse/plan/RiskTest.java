package dev.joao.skeptic.analyse.plan;

import static dev.joao.skeptic.analyse.impact.PrFixture.entry;
import static dev.joao.skeptic.analyse.impact.PrFixture.site;
import static dev.joao.skeptic.analyse.impact.PrFixture.src;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.impact.PrFixture;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Each term of the risk formula (DESIGN §6.6), its weights and the order it gives. */
class RiskTest {
    static final String SERVICE = "src/main/java/a/service/Svc.java";
    static final String WORK = "a.Svc#work()";
    static final String OTHER = "a.Svc#other()";

    /** A class with two changed methods, {@code work} and {@code other}, at the given path. */
    static PrFixture svc(String path) {
        return new PrFixture(
                        Map.of(
                                path,
                                src(
                                        "class Svc {",
                                        "    void work() {",
                                        "        int x = 1;",
                                        "    }",
                                        "",
                                        "    void other() {",
                                        "        int y = 1;",
                                        "    }",
                                        "}")),
                        Map.of(
                                path,
                                src(
                                        "class Svc {",
                                        "    void work() {",
                                        "        int x = 2;",
                                        "    }",
                                        "",
                                        "    void other() {",
                                        "        int y = 2;",
                                        "    }",
                                        "}")))
                .ready()
                .modified(SymbolKind.METHOD, WORK, path, "void work()", ChangeKind.BODY)
                .modified(SymbolKind.METHOD, OTHER, path, "void other()", ChangeKind.BODY);
    }

    static RiskBreakdown risk(PlanReport report, String symbol) {
        return Plans.unitOf(report, symbol).risk();
    }

    @Test
    void theLayerTermIsTheUnitsLayerWeight() {
        assertThat(risk(Plans.build(svc(SERVICE)), WORK).layer()).isEqualTo(2.0);
        assertThat(risk(Plans.build(svc("src/main/java/a/model/Svc.java")), WORK)
                        .layer())
                .isEqualTo(1.5);
    }

    @Test
    void theCallersTermCountsDistinctDirectCallersOutsideTheUnit() {
        PrFixture pr = svc(SERVICE);
        pr.intel.callers(
                SymbolId.of(WORK),
                List.of(
                        site("a.A#a()", WORK, SERVICE, 1, 1),
                        site("a.A#a()", WORK, SERVICE, 2, 1),
                        site("a.B#b()", WORK, SERVICE, 3, 1),
                        site("a.D#d()", WORK, SERVICE, 4, 1),
                        site(OTHER, WORK, SERVICE, 7, 1),
                        site("a.E#e()", "a.A#a()", SERVICE, 5, 2)));
        pr.intel.callers(SymbolId.of(OTHER), List.of(site(WORK, OTHER, SERVICE, 3, 1)));

        PlannedUnit unit = Plans.unitOf(Plans.build(pr), WORK);

        assertThat(unit.symbols()).hasSize(2);
        assertThat(unit.risk().callers()).isCloseTo(Math.log(4), within(1e-9));
    }

    @Test
    void theEntryPointsTermCountsDistinctEntryPointsButTests() {
        PrFixture pr = svc(SERVICE);
        EntryPath q = new EntryPath(entry("a.Api#q()", EntryPointKind.GRAPHQL_QUERY, "GraphQL query q"), List.of());
        EntryPath r = new EntryPath(entry("a.Rest#r()", EntryPointKind.REST, "GET /r"), List.of());
        EntryPath t = new EntryPath(entry("a.SvcTest#t()", EntryPointKind.TEST, "Test SvcTest#t"), List.of());
        pr.intel.paths(SymbolId.of(WORK), List.of(q, r, t));
        pr.intel.paths(SymbolId.of(OTHER), List.of(q));
        pr.intel.callers(SymbolId.of(OTHER), List.of(site(WORK, OTHER, SERVICE, 3, 1)));

        assertThat(risk(Plans.build(pr), WORK).entryPoints()).isEqualTo(2.0);
    }

    @Test
    void aCrossCuttingSymbolCountsEveryEntryPointItAppliesTo() {
        PrFixture pr = svc(SERVICE);
        CrossCutting wrapper = new CrossCutting(
                SymbolId.of("a.Common#sync()"),
                CrossCutting.Kind.GRAPHQL_WRAPPER,
                40,
                Set.of(EntryPointKind.GRAPHQL_FIELD),
                List.of(),
                "n");
        pr.intel.paths(
                SymbolId.of(WORK),
                new PathResult(
                        List.of(new EntryPath(entry("a.Rest#r()", EntryPointKind.REST, "GET /r"), List.of())),
                        false,
                        Set.of(EntryPointKind.values()),
                        false,
                        Optional.of(wrapper)));

        assertThat(risk(Plans.build(pr), WORK).entryPoints()).isEqualTo(41.0);
    }

    @Test
    void theSignalsTermSumsTheUnitsSignals() {
        PrFixture pr = svc(SERVICE);
        PlanReport report = Plans.build(
                pr,
                List.of(
                        Plans.signal(
                                "dao-without-tenant-scope",
                                Optional.of(WORK),
                                Optional.empty(),
                                OptionalInt.empty(),
                                2.5),
                        Plans.signal("broad-catch", Optional.empty(), Optional.of(SERVICE), OptionalInt.of(3), 1.0),
                        Plans.signal("empty-catch", Optional.empty(), Optional.of(SERVICE), OptionalInt.of(7), 1.5)));

        assertThat(risk(report, WORK).signals()).isEqualTo(3.5);
        assertThat(risk(report, OTHER).signals()).isEqualTo(1.5);
    }

    @Test
    void theNoTestTermAppliesOnlyWhenACompleteSearchFoundNoTest() {
        RiskWeights weights = RiskWeights.defaults();
        assertThat(risk(Plans.build(svc(SERVICE)), WORK).noTest()).isEqualTo(weights.noTest());

        PrFixture tested = svc(SERVICE);
        tested.intel.paths(
                SymbolId.of(WORK),
                List.of(new EntryPath(entry("a.SvcTest#t()", EntryPointKind.TEST, "Test SvcTest#t"), List.of())));
        assertThat(risk(Plans.build(tested), WORK).noTest()).isZero();

        PrFixture unknown = svc(SERVICE);
        unknown.intel.paths(SymbolId.of(WORK), new PathResult(List.of(), false, Set.of(EntryPointKind.MAIN), false));
        assertThat(risk(Plans.build(unknown), WORK).noTest()).isZero();

        PrFixture cut = svc(SERVICE);
        cut.intel.paths(SymbolId.of(WORK), new PathResult(List.of(), true));
        assertThat(risk(Plans.build(cut), WORK).noTest()).isZero();
    }

    @Test
    void fieldsAloneNeverCountAsUntested() {
        PrFixture pr = new PrFixture(
                        Map.of(SERVICE, src("class Svc {", "    int a = 1;", "}")),
                        Map.of(SERVICE, src("class Svc {", "    int a = 2;", "}")))
                .ready()
                .modified(SymbolKind.FIELD, "a.Svc#a", SERVICE, "int a", ChangeKind.BODY);

        assertThat(risk(Plans.build(pr), "a.Svc#a").noTest()).isZero();
    }

    @Test
    void testOnlyAndDocsOnlyUnitsAreDiscountedAndNeverUntested() {
        PrFixture tests = svc("src/test/java/a/SvcTest.java");
        RiskBreakdown r = risk(Plans.build(tests), WORK);
        assertThat(r.testOrDocsOnly()).isEqualTo(RiskWeights.defaults().testOrDocsOnly());
        assertThat(r.noTest()).isZero();
        assertThat(r.total()).isEqualTo(0.5 - 2.0);

        PrFixture docs = new PrFixture(Map.of("docs/a.md", "a\n"), Map.of("docs/a.md", "b\n")).ready();
        PlannedUnit doc = Plans.build(docs).units().getFirst();
        assertThat(doc.risk().testOrDocsOnly()).isEqualTo(2.0);
        assertThat(doc.unit().risk()).isEqualTo(-1.8);

        assertThat(risk(Plans.build(svc(SERVICE)), WORK).testOrDocsOnly()).isZero();
    }

    @Test
    void theTotalAddsEveryTermAndTakesTheDiscount() {
        RiskBreakdown r = new RiskBreakdown(2.0, Math.log(3), 4, 1.5, 1.5, 2.0);
        assertThat(r.total()).isEqualTo(Math.round((2.0 + Math.log(3) + 4 + 1.5 + 1.5 - 2.0) * 10_000.0) / 10_000.0);
        assertThat(new RiskBreakdown(1, 0, 0, 0, 0, 0).total()).isEqualTo(1.0);
    }

    @Test
    void weightsComeFromTheResourceAndCanBeReplaced() {
        assertThat(RiskWeights.defaults()).isEqualTo(new RiskWeights(1.5, 2.0));
        PlanReport custom = Plans.build(svc(SERVICE), List.of(), new RiskWeights(5.0, 7.0), List.of());
        assertThat(risk(custom, WORK).noTest()).isEqualTo(5.0);
        PlanReport tests =
                Plans.build(svc("src/test/java/a/SvcTest.java"), List.of(), new RiskWeights(5.0, 7.0), List.of());
        assertThat(risk(tests, WORK).testOrDocsOnly()).isEqualTo(7.0);

        assertThat(RiskWeights.parse("{\"noTest\": 3, \"testOrDocsOnly\": 0.5}"))
                .isEqualTo(new RiskWeights(3, 0.5));
        assertThatThrownBy(() -> RiskWeights.parse("{\"noTest\": 3}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RiskWeights.parse("{\"noTest\": \"x\", \"testOrDocsOnly\": 1}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RiskWeights.parse("not json")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RiskWeights(-1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RiskWeights(0, Double.NaN)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unitsAreOrderedByRiskThenPathThenSymbolId() {
        PrFixture pr = new PrFixture(
                        Map.of(
                                SERVICE,
                                src(
                                        "class Svc {",
                                        "    void b() {",
                                        "        x();",
                                        "    }",
                                        "    void a() {",
                                        "        x();",
                                        "    }",
                                        "}"),
                                "a/app.yml",
                                "a: 1\n",
                                "z/BUILD",
                                "x\n"),
                        Map.of(
                                SERVICE,
                                src(
                                        "class Svc {",
                                        "    void b() {",
                                        "        y();",
                                        "    }",
                                        "    void a() {",
                                        "        y();",
                                        "    }",
                                        "}"),
                                "a/app.yml",
                                "a: 2\n",
                                "z/BUILD",
                                "y\n"))
                .ready()
                .modified(SymbolKind.METHOD, "a.Svc#b()", SERVICE, "void b()", ChangeKind.BODY)
                .modified(SymbolKind.METHOD, "a.Svc#a()", SERVICE, "void a()", ChangeKind.BODY);

        List<String> titles =
                Plans.build(pr).units().stream().map(u -> u.unit().title()).toList();

        assertThat(titles).containsExactly("Svc#a", "Svc#b", "a/app.yml", "z/BUILD");
        assertThat(Plans.build(pr).units().stream().map(u -> u.unit().id()).toList())
                .containsExactly("U1", "U2", "U3", "U4");
        assertThat(Plans.build(pr).units().stream()
                        .map(u -> u.unit().position())
                        .toList())
                .containsExactly(1, 2, 3, 4);
    }

    @Test
    void equalRisksAreOrderedByPathWhateverKindOfUnit() {
        String model = "src/main/java/m/model/M.java";
        PrFixture pr = new PrFixture(
                        Map.of(model, src("class M {", "    int f = 1;", "}"), "a/x.yml", "a: 1\n"),
                        Map.of(model, src("class M {", "    int f = 2;", "}"), "a/x.yml", "a: 2\n"))
                .ready()
                .modified(SymbolKind.FIELD, "m.M#f", model, "int f", ChangeKind.BODY);

        List<PlannedUnit> units = Plans.build(pr).units();

        assertThat(units).extracting(u -> u.unit().risk()).containsExactly(1.5, 1.5);
        assertThat(units).extracting(u -> u.unit().title()).containsExactly("a/x.yml", "M#f");
    }
}
