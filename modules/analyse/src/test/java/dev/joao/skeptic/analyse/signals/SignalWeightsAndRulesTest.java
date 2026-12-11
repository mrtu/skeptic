package dev.joao.skeptic.analyse.signals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.analyse.internal.signals.AppliedMigrationEditedDetector;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SignalWeightsAndRulesTest {
    @Test
    void everyKindHasADefaultWeight() {
        assertThat(SignalWeights.DEFAULTS.keySet()).containsExactlyInAnyOrderElementsOf(SignalKinds.ALL);
        assertThat(SignalWeights.defaults().weight("new-entry-point")).isEqualTo(3.0);
        assertThat(SignalWeights.defaults().weight("todo-without-ticket")).isEqualTo(0.25);
    }

    @Test
    void anOverrideReplacesOneWeightAndReachesTheSignals() {
        SignalWeights weights = SignalWeights.withOverrides(Map.of("applied-migration-edited", 7.5));

        assertThat(weights.weight("applied-migration-edited")).isEqualTo(7.5);
        assertThat(weights.weight("broad-catch")).isEqualTo(1.0);

        String path = "db/migration/V1__a.sql";
        Pr pr = Pr.of(Map.of(path, "select 1;\n"), Map.of(path, "select 2;\n"));
        SignalReport report = new SignalRunner(
                        java.util.List.of(new AppliedMigrationEditedDetector()), SignalRules.defaults(), weights)
                .run(pr.scope(), pr.diff(), pr.changes(), pr.git, pr.facts, pr.intel);
        assertThat(report.signals())
                .singleElement()
                .satisfies(s -> assertThat(s.weight()).isEqualTo(7.5));
    }

    @Test
    void badOverridesAreRefused() {
        assertThatThrownBy(() -> SignalWeights.withOverrides(Map.of("no-such-kind", 1.0)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignalWeights.withOverrides(Map.of("broad-catch", -1.0)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignalWeights.withOverrides(Map.of("broad-catch", Double.NaN)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignalWeights.defaults().weight("no-such-kind"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theDefaultRulesMatchNetspringShapedNames() {
        SignalRules rules = SignalRules.defaults();

        assertThat(rules.isDao(SymbolId.of("io.netspring.polymon.ExperimentDao#get(long)")))
                .isTrue();
        assertThat(rules.isDao(SymbolId.of("io.netspring.dao.Things#get(long)")))
                .isTrue();
        assertThat(rules.isDao(SymbolId.of("io.netspring.Outer$InnerRepository#get()")))
                .isTrue();
        assertThat(rules.isDao(SymbolId.of("io.netspring.daoish.Things#get(long)")))
                .isFalse();
        assertThat(rules.isDao(SymbolId.of("io.netspring.DaoFactory#get()"))).isFalse();
        assertThat(rules.isQuery(SymbolId.of("org.jdbi.v3.core.Handle#createQuery(java.lang.String)")))
                .isTrue();
        assertThat(rules.isHttp(SymbolId.of("java.net.http.HttpClient#send(java.net.http.HttpRequest,x)")))
                .isTrue();
        assertThat(rules.isHttp(SymbolId.of("io.netspring.SlackApiClient#post()")))
                .isTrue();
        assertThat(rules.isHttp(SymbolId.of("io.netspring.Http#post()"))).isFalse();
        assertThat(rules.isTenantParameter("long", "OrgId")).isTrue();
        assertThat(rules.isTenantParameter("java.util.List<OrgId>", "ids")).isFalse();
        assertThat(rules.isTenantParameter("io.netspring.AppId", "x")).isTrue();
        assertThat(rules.isBroadCatchType("java.lang.Exception")).isTrue();
        assertThat(rules.isBroadCatchType("RuntimeException")).isFalse();
        assertThat(rules.isMigrationFile(RepoPath.of("x/db/migration/V12__add.sql")))
                .isTrue();
        assertThat(rules.isMigrationFile(RepoPath.of("x/db/migration/R__views.sql")))
                .isFalse();
        assertThat(rules.namesTicket("TODO ANA-3 later")).isTrue();
        assertThat(rules.namesTicket("TODO later")).isFalse();
    }

    @Test
    void rulesAreTunedThroughTheirJson() {
        String json = RulesJson.defaults().replace("\"daoTypeNames\": [", "\"daoTypeNames\": [\"*Store\", ");

        assertThat(SignalRules.parse(json).isDao(SymbolId.of("a.ThingStore#get()")))
                .isTrue();
        assertThat(SignalRules.defaults().isDao(SymbolId.of("a.ThingStore#get()")))
                .isFalse();
    }

    @Test
    void badRulesAreRefused() {
        assertThatThrownBy(() -> SignalRules.parse("[]")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignalRules.parse("{")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignalRules.parse(RulesJson.defaults().replace("\"daoPackages\"", "\"x\"")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("daoPackages");
        assertThatThrownBy(() -> SignalRules.parse(RulesJson.withHighFanIn(0)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignalRules.parse(
                        RulesJson.defaults().replace("\"ticketPattern\": \"", "\"ticketPattern\": \"(")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ticketPattern");
        assertThatThrownBy(() -> SignalRules.parse(RulesJson.defaults().replace("\"*.properties\"", "\"/abs\"")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
