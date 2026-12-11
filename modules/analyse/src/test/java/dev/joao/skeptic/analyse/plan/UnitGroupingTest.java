package dev.joao.skeptic.analyse.plan;

import static dev.joao.skeptic.analyse.impact.PrFixture.site;
import static dev.joao.skeptic.analyse.impact.PrFixture.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.impact.PrFixture;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.ReviewUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/** How changes are grouped into review units, and which unit each signal goes to. */
class UnitGroupingTest {
    static final String P = "src/main/java/a/service/Svc.java";
    static final String MAIN = "a.Svc#main()";
    static final String HELPER = "a.Svc#helper()";
    static final String OTHER = "a.Svc#other()";

    static PrFixture three() {
        String base = src(
                "class Svc {",
                "    void main() {",
                "        int a = 1;",
                "    }",
                "",
                "    void helper() {",
                "        int b = 1;",
                "    }",
                "",
                "    void other() {",
                "        int c = 1;",
                "    }",
                "}");
        return new PrFixture(Map.of(P, base), Map.of(P, base.replace("= 1", "= 2")))
                .ready()
                .modified(SymbolKind.METHOD, MAIN, P, "void main()", ChangeKind.BODY)
                .modified(SymbolKind.METHOD, HELPER, P, "void helper()", ChangeKind.BODY)
                .modified(SymbolKind.METHOD, OTHER, P, "void other()", ChangeKind.BODY);
    }

    static List<List<SymbolId>> units(PlanReport report) {
        return report.plan().units().stream()
                .map(ReviewUnit::symbols)
                .sorted((a, b) -> a.getFirst().compareTo(b.getFirst()))
                .toList();
    }

    @Test
    void oneUnitPerChangedMember() {
        assertThat(units(Plans.build(three())))
                .containsExactly(List.of(SymbolId.of(HELPER)), List.of(SymbolId.of(MAIN)), List.of(SymbolId.of(OTHER)));
    }

    @Test
    void aMemberWhoseOnlyCallerIsAnotherChangedMemberOfItsTypeJoinsIt() {
        PrFixture pr = three();
        pr.intel.callers(SymbolId.of(HELPER), List.of(site(MAIN, HELPER, P, 3, 1), site("a.X#x()", MAIN, P, 1, 2)));

        PlanReport report = Plans.build(pr);

        assertThat(units(report))
                .containsExactly(List.of(SymbolId.of(MAIN), SymbolId.of(HELPER)), List.of(SymbolId.of(OTHER)));
        assertThat(Plans.unitOf(report, HELPER).unit().title()).isEqualTo("Svc#main and 1 more");
        assertThat(Plans.unitOf(report, HELPER).kind()).isEqualTo(PlannedUnit.Kind.MEMBER);
    }

    @Test
    void aMemberThatOnlyCallsAnotherChangedMemberOfItsTypeJoinsIt() {
        PrFixture pr = three();
        pr.intel.callees(SymbolId.of(OTHER), List.of(site(OTHER, MAIN, P, 11, 1), site(OTHER, MAIN, P, 12, 1)));

        assertThat(units(Plans.build(pr)))
                .containsExactly(List.of(SymbolId.of(HELPER)), List.of(SymbolId.of(MAIN), SymbolId.of(OTHER)));
    }

    @Test
    void membersOfAnotherTypeOrUnchangedOnesNeverJoin() {
        PrFixture pr = three();
        pr.intel.callers(SymbolId.of(HELPER), List.of(site("a.Other#main()", HELPER, P, 3, 1)));
        pr.intel.callees(SymbolId.of(OTHER), List.of(site(OTHER, "a.Svc#unchanged()", P, 11, 1)));

        assertThat(units(Plans.build(pr))).hasSize(3);
    }

    @Test
    void twoCallersOrTwoCalleesKeepAMemberApart() {
        PrFixture pr = three();
        pr.intel.callers(SymbolId.of(HELPER), List.of(site(MAIN, HELPER, P, 3, 1), site(OTHER, HELPER, P, 11, 1)));
        pr.intel.callees(SymbolId.of(HELPER), List.of(site(HELPER, MAIN, P, 7, 1), site(HELPER, OTHER, P, 7, 1)));

        assertThat(units(Plans.build(pr))).hasSize(3);
    }

    @Test
    void aCutCallersListNeverGroups() {
        PrFixture pr = three();
        pr.intel.callers(SymbolId.of(HELPER), new CallerResult(List.of(site(MAIN, HELPER, P, 3, 1)), true));

        assertThat(units(Plans.build(pr))).hasSize(3);
    }

    @Test
    void aCycleOfJoinsEndsAtTheSmallestId() {
        PrFixture pr = three();
        CallSite mainToHelper = site(MAIN, HELPER, P, 3, 1);
        CallSite helperToMain = site(HELPER, MAIN, P, 7, 1);
        pr.intel.callers(SymbolId.of(HELPER), List.of(mainToHelper));
        pr.intel.callers(SymbolId.of(MAIN), List.of(helperToMain));

        PlanReport report = Plans.build(pr);

        assertThat(units(report))
                .containsExactly(List.of(SymbolId.of(HELPER), SymbolId.of(MAIN)), List.of(SymbolId.of(OTHER)));
    }

    @Test
    void aTypeAddedWholeIsOneUnitWithItsNestedTypes() {
        String path = "src/main/java/a/model/Org.java";
        PrFixture pr = new PrFixture(
                        Map.of("x.txt", "x\n"),
                        Map.of(
                                "x.txt",
                                "x\n",
                                path,
                                src(
                                        "public class Org {",
                                        "    private String id;",
                                        "",
                                        "    public String id() {",
                                        "        return id;",
                                        "    }",
                                        "",
                                        "    static class Inner {",
                                        "        void in() {",
                                        "        }",
                                        "    }",
                                        "}")))
                .ready()
                .added(SymbolKind.CLASS, "a.Org", path, "public class Org")
                .added(SymbolKind.FIELD, "a.Org#id", path, "String id;")
                .added(SymbolKind.METHOD, "a.Org#id()", path, "String id()")
                .added(SymbolKind.CLASS, "a.Org$Inner", path, "class Inner")
                .added(SymbolKind.METHOD, "a.Org$Inner#in()", path, "void in()");

        PlanReport report = Plans.build(pr);

        assertThat(report.units()).singleElement().satisfies(u -> {
            assertThat(u.kind()).isEqualTo(PlannedUnit.Kind.ADDED_TYPE);
            assertThat(u.unit().title()).isEqualTo("Org (added type)");
            assertThat(u.unit().symbols()).hasSize(5).first().isEqualTo(SymbolId.of("a.Org"));
        });
    }

    @Test
    void aTypeRemovedWholeIsOneUnit() {
        String path = "src/main/java/a/model/Org.java";
        PrFixture pr = new PrFixture(
                        Map.of(path, src("public class Org {", "    void a() {", "    }", "}")), Map.of("x.txt", "x\n"))
                .ready()
                .removed(SymbolKind.CLASS, "a.Org", path, "public class Org")
                .removed(SymbolKind.METHOD, "a.Org#a()", path, "void a()");

        PlannedUnit unit = Plans.build(pr).units().stream()
                .filter(u -> u.kind() != PlannedUnit.Kind.FILES)
                .findFirst()
                .orElseThrow();

        assertThat(unit.kind()).isEqualTo(PlannedUnit.Kind.REMOVED_TYPE);
        assertThat(unit.unit().title()).isEqualTo("Org (removed type)");
        assertThat(unit.unit().symbols()).containsExactly(SymbolId.of("a.Org"), SymbolId.of("a.Org#a()"));
    }

    @Test
    void filesWithoutChangedSymbolsAreGroupedByLayer() {
        PrFixture pr = new PrFixture(
                        Map.of("firewatch/a.ts", "a\n", "firewatch/b.ts", "b\n", "app.yml", "c: 1\n"),
                        Map.of("firewatch/a.ts", "a2\n", "firewatch/b.ts", "b2\n", "app.yml", "c: 2\n"))
                .ready();

        PlanReport report = Plans.build(pr);

        assertThat(report.units()).hasSize(2).allMatch(u -> u.kind() == PlannedUnit.Kind.FILES);
        PlannedUnit frontend = report.units().stream()
                .filter(u -> u.layer().name().equals("frontend"))
                .findFirst()
                .orElseThrow();
        assertThat(frontend.unit().title()).isEqualTo("frontend: 2 files");
        assertThat(frontend.unit().paths())
                .containsExactly(RepoPath.of("firewatch/a.ts"), RepoPath.of("firewatch/b.ts"));
        assertThat(report.units().stream().map(u -> u.unit().title())).contains("app.yml");
    }

    @Test
    void javaFilesWhoseSymbolsAreUnknownAreFileUnitsThatSaySo() {
        PrFixture pr = new PrFixture(Map.of(P, "class Svc {}\n"), Map.of(P, "class Svc { }\n"));
        pr.facts.at(pr.base);

        PlanReport report = Plans.build(pr);

        assertThat(report.impact().symbolsAvailable()).isFalse();
        assertThat(report.units()).singleElement().satisfies(u -> {
            assertThat(u.kind()).isEqualTo(PlannedUnit.Kind.FILES);
            assertThat(u.unit().bundleJson()).contains("symbols unknown for " + P);
        });
    }

    @Test
    void signalsGoToTheSymbolsUnitThenTheInnermostDeclarationThenTheFile() {
        PrFixture pr = new PrFixture(
                        Map.of(
                                P,
                                src("class Svc {", "    void main() {", "        int a = 1;", "    }", "}"),
                                "app.yml",
                                "a: 1\n"),
                        Map.of(
                                P,
                                src("class Svc {", "    void main() {", "        int a = 2;", "    }", "}"),
                                "app.yml",
                                "a: 2\n"))
                .ready()
                .modified(SymbolKind.CLASS, "a.Svc", P, "class Svc", ChangeKind.BODY)
                .modified(SymbolKind.METHOD, MAIN, P, "void main()", ChangeKind.BODY);
        var bySymbol = Plans.signal("high-fan-in", Optional.of("a.Svc"), Optional.of(P), OptionalInt.of(3), 1);
        var byLine = Plans.signal("broad-catch", Optional.empty(), Optional.of(P), OptionalInt.of(3), 1);
        var byPath = Plans.signal("new-config-key", Optional.empty(), Optional.of("app.yml"), OptionalInt.of(1), 1);
        var prWide = Plans.signal("new-dependency", Optional.empty(), Optional.of("BUILD"), OptionalInt.empty(), 1);
        var noPath = Plans.signal("todo-without-ticket", Optional.empty(), Optional.empty(), OptionalInt.empty(), 1);

        PlanReport report = Plans.build(pr, List.of(bySymbol, byLine, byPath, prWide, noPath));

        assertThat(Plans.unitOf(report, "a.Svc").unit().signals()).containsExactly(bySymbol);
        assertThat(Plans.unitOf(report, MAIN).unit().signals()).containsExactly(byLine);
        assertThat(report.units().stream()
                        .filter(u -> u.kind() == PlannedUnit.Kind.FILES)
                        .findFirst()
                        .orElseThrow()
                        .unit()
                        .signals())
                .containsExactly(byPath);
        assertThat(report.plan().signals()).containsExactly(prWide, noPath);
    }

    @Test
    void aRemovedSymbolsSignalGoesToItsUnitByItsMergeBaseId() {
        PrFixture pr = new PrFixture(
                        Map.of(P, src("class Svc {", "    void gone() {", "    }", "}")),
                        Map.of(P, src("class Svc {", "}")))
                .ready()
                .removed(SymbolKind.METHOD, "a.Svc#gone()", P, "void gone()");
        var s = Plans.signal(
                "test-deleted-with-code", Optional.of("a.Svc#gone()"), Optional.of(P), OptionalInt.empty(), 2);

        PlanReport report = Plans.build(pr, List.of(s));

        assertThat(Plans.unitOf(report, "a.Svc#gone()").unit().signals()).containsExactly(s);
        assertThat(Plans.unitOf(report, "a.Svc#gone()").unit().paths()).containsExactly(RepoPath.of(P));
    }
}
