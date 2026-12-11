package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.DaoWithoutTenantScopeDetector;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class DaoWithoutTenantScopeDetectorTest {
    private static final String PATH = "src/a/Svc.java";
    private static final String DAO_PATH = "src/a/dao/ThingDao.java";
    private static final String RUN = "a.Svc#run()";

    private static Pr pr(String headCall, String daoMethod, String daoSignature) {
        Pr pr = Pr.of(
                Map.of(PATH, src("package a;", "class Svc {", "    void run() {", "        log();", "    }", "}")),
                Map.of(
                        PATH,
                        src("package a;", "class Svc {", "    void run() {", "        " + headCall, "    }", "}")));
        for (var side : List.of(pr.base(), pr.head())) {
            side.symbol(Pr.type("a.Svc", PATH, 2, 6)).symbol(Pr.method(RUN, PATH, 3, 5, "void run()"));
        }
        pr.head()
                .symbol(Pr.type("a.dao.ThingDao", DAO_PATH, 1, 20))
                .symbol(Pr.method(daoMethod, DAO_PATH, 3, 5, daoSignature))
                .call(RUN, daoMethod, PATH, 4);
        return pr;
    }

    @Test
    void anAddedCallToADaoMethodWithNoTenantParameterIsASignal() {
        List<Signal> signals = pr(
                        "dao.list(\"x\");",
                        "a.dao.ThingDao#list(java.lang.String)",
                        "public List<Thing> list(String name)")
                .signals(new DaoWithoutTenantScopeDetector());

        assertThat(signals).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("dao-without-tenant-scope");
            assertThat(s.symbol()).isEqualTo(Optional.of(SymbolId.of(RUN)));
            assertThat(s.line()).isEqualTo(OptionalInt.of(4));
            assertThat(s.message()).contains("\"ThingDao#list\"");
        });
    }

    @Test
    void aDaoMethodTakingAnOrgOrAppIdIsScoped() {
        assertThat(pr("dao.forOrg(1L);", "a.dao.ThingDao#forOrg(long)", "public List<Thing> forOrg(final long orgId)")
                        .signals(new DaoWithoutTenantScopeDetector()))
                .isEmpty();
        assertThat(pr(
                                "dao.forApp(1L, m);",
                                "a.dao.ThingDao#forApp(long,java.util.Map)",
                                "public List<Thing> forApp(@Bind(\"app\") long appId, Map<String, Long> more)")
                        .signals(new DaoWithoutTenantScopeDetector()))
                .isEmpty();
        assertThat(pr("dao.get(org);", "a.dao.ThingDao#get(a.OrgId)", "public Thing get(OrgId org)")
                        .signals(new DaoWithoutTenantScopeDetector()))
                .isEmpty();
    }

    @Test
    void aCallToATypeThatIsNotADaoIsNotASignal() {
        Pr pr = Pr.of(
                Map.of(PATH, src("package a;", "class Svc {", "    void run() {", "        log();", "    }", "}")),
                Map.of(
                        PATH,
                        src("package a;", "class Svc {", "    void run() {", "        util.list();", "    }", "}")));
        for (var side : List.of(pr.base(), pr.head())) {
            side.symbol(Pr.type("a.Svc", PATH, 2, 6)).symbol(Pr.method(RUN, PATH, 3, 5, "void run()"));
        }
        pr.head()
                .symbol(Pr.method("a.Util#list()", "src/a/Util.java", 3, 5, "public List<Thing> list()"))
                .call(RUN, "a.Util#list()", PATH, 4);

        assertThat(pr.signals(new DaoWithoutTenantScopeDetector())).isEmpty();
    }

    @Test
    void aDaoMethodTheIndexDoesNotDeclareIsNotJudgedAndSaysSo() {
        Pr pr = pr("dao.list(\"x\");", "a.dao.ThingDao#list(java.lang.String)", "public List<Thing> list(String name)");
        pr.head().call(RUN, "a.dao.OtherDao#all()", PATH, 4);

        SignalReport report = pr.run(new DaoWithoutTenantScopeDetector());

        assertThat(report.signals()).hasSize(1);
        assertThat(report.outcome("dao-without-tenant-scope").orElseThrow().notes())
                .singleElement()
                .asString()
                .contains("1 DAO calls");
    }

    @Test
    void withoutTheHeadIndexItIsSkipped() {
        Pr pr = Pr.of(Map.of(PATH, "class A {}\n"), Map.of(PATH, "class A { }\n"));

        assertThat(pr.run(new DaoWithoutTenantScopeDetector())
                        .outcome("dao-without-tenant-scope")
                        .orElseThrow()
                        .status())
                .isEqualTo(DetectorOutcome.Status.SKIPPED);
    }
}
