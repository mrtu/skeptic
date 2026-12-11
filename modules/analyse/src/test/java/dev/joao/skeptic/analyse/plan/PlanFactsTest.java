package dev.joao.skeptic.analyse.plan;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.changes.ChangedFile;
import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.analyse.changes.Layer;
import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.analyse.facts.FactsSummaryRenderer;
import dev.joao.skeptic.analyse.impact.PrFixture;
import dev.joao.skeptic.core.code.CompileErrorSource;
import dev.joao.skeptic.core.code.CompileErrorSource.CompileError;
import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.MutableClock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The tier 3 and 4 facts (DESIGN §6.7) of the fixture PR, and what they say when the index can't answer. */
class PlanFactsTest {
    static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");

    static FactContext context(PrFixture pr) {
        PrSnapshot snapshot = new PrSnapshot(
                pr.scope().pr(),
                "Save experiments per org",
                "someone",
                "https://example.invalid/pull/7",
                "master",
                pr.head,
                pr.base,
                pr.base,
                NOW,
                new PrContext(
                        pr.scope().pr(),
                        "Save experiments per org",
                        "someone",
                        "",
                        "OPEN",
                        "master",
                        pr.base,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of()));
        return new FactContext(pr.scope(), snapshot, pr.diff());
    }

    /** Errors by commit, read as the index's would be. */
    record Errors(Map<CommitSha, List<CompileError>> byCommit) implements CompileErrorSource {
        @Override
        public List<CompileError> errors(CommitSha commit, Optional<RepoPath> path, int limit) {
            return byCommit.getOrDefault(commit, List.of()).stream()
                    .limit(limit)
                    .toList();
        }
    }

    static CompileError error(String path, int line, String message) {
        return new CompileError(RepoPath.of(path), line, message);
    }

    static FactsPack pack(PrFixture pr, PlanReport report, Optional<CompileErrorSource> errors) {
        return new FactsBuilder(PlanFacts.providers(report, pr.facts, errors), new MutableClock(NOW))
                .build(context(pr));
    }

    static Fact only(FactsPack pack, FactKind kind) {
        return pack.facts().stream().filter(f -> f.kind() == kind).findFirst().orElseThrow();
    }

    static Errors fixtureErrors(PrFixture pr) {
        return new Errors(Map.of(
                pr.base,
                List.of(
                        error(SavePerOrgPr.S, 4, "cannot find symbol Store"),
                        error(SavePerOrgPr.D, 5, "cannot find symbol jdbi")),
                pr.head,
                List.of(
                        error(SavePerOrgPr.S, 6, "cannot find symbol Store"),
                        error(SavePerOrgPr.D, 5, "cannot find symbol jdbi"),
                        error(SavePerOrgPr.F, 10, "cannot find symbol OrgId"))));
    }

    @Test
    void theFixturesFactsMatchTheirGolden() throws Exception {
        PrFixture pr = SavePerOrgPr.pr();
        PlanReport report = new PlanBuilder().build(SavePerOrgPr.input(pr));

        FactsPack pack = pack(pr, report, Optional.of(fixtureErrors(pr)));

        Goldens.check("save-per-org-facts.json", Goldens.MAPPER.writeValueAsString(pack) + "\n");
        assertThat(pack.facts().stream().map(Fact::kind))
                .containsExactly(
                        FactKind.NEW_COMPILE_ERROR,
                        FactKind.CHANGED_SYMBOL,
                        FactKind.TEST_REACH,
                        FactKind.UNTESTED_SYMBOL,
                        FactKind.CHANGE_KIND,
                        FactKind.ENTRY_POINT_REACHED,
                        FactKind.GRAPH_DIFF,
                        FactKind.RISK);
        assertThat(pack.facts())
                .allMatch(f -> f.source() == FactSource.INDEX && f.commit().equals(pr.head));
    }

    @Test
    void theSummaryWithEveryTierStaysUnderTheTokenCapAndKeepsTiersThreeAndFour() throws Exception {
        PrFixture pr = SavePerOrgPr.pr();
        PlanReport report = new PlanBuilder().build(SavePerOrgPr.input(pr));
        FactsPack tier1 = FactsBuilder.tier1(SavePerOrgPr.findings(), new MutableClock(NOW))
                .build(context(pr));
        List<FactProvider> providers = new ArrayList<>();
        providers.add(c -> tier1.facts());
        providers.addAll(PlanFacts.providers(report, pr.facts, Optional.of(fixtureErrors(pr))));

        FactsPack pack = new FactsBuilder(providers, new MutableClock(NOW)).build(context(pr));
        String summary = new FactsSummaryRenderer().render(pack);

        Goldens.check("save-per-org-summary.md", summary);
        assertThat(summary.length() / 4).isLessThanOrEqualTo(2000);
        assertThat(summary).doesNotContain("Dropped");
        for (String kind : List.of(
                "NEW_COMPILE_ERROR",
                "CHANGED_SYMBOL",
                "TEST_REACH",
                "UNTESTED_SYMBOL",
                "CHANGE_KIND",
                "ENTRY_POINT_REACHED",
                "GRAPH_DIFF",
                "RISK")) {
            assertThat(summary).contains("**" + kind + "**");
        }
    }

    @Test
    void newCompileErrorsAreTheHeadsNotAtTheMergeBaseByFileAndMessage() throws Exception {
        PrFixture pr = SavePerOrgPr.pr();
        FactsPack pack = pack(pr, SavePerOrgPr.plan(), Optional.of(fixtureErrors(pr)));

        Fact fact = only(pack, FactKind.NEW_COMPILE_ERROR);
        JsonNode payload = Goldens.MAPPER.readTree(fact.payloadJson());

        assertThat(fact.title()).isEqualTo("1 compile error at the head that the merge-base does not have, in 1 file");
        assertThat(payload.get("count").asInt()).isEqualTo(1);
        assertThat(payload.get("errors").get(0).get("message").asString()).isEqualTo("cannot find symbol OrgId");
        assertThat(payload.get("truncated").asBoolean()).isFalse();
    }

    @Test
    void anErrorRepeatedAtTheHeadCountsOnceMore() throws Exception {
        PrFixture pr = SavePerOrgPr.pr();
        Errors errors = new Errors(Map.of(
                pr.base,
                List.of(error(SavePerOrgPr.S, 4, "x")),
                pr.head,
                List.of(error(SavePerOrgPr.S, 4, "x"), error(SavePerOrgPr.S, 9, "x"))));

        Fact fact = only(pack(pr, SavePerOrgPr.plan(), Optional.of(errors)), FactKind.NEW_COMPILE_ERROR);

        assertThat(Goldens.MAPPER.readTree(fact.payloadJson()).get("count").asInt())
                .isEqualTo(1);
        assertThat(only(pack(pr, SavePerOrgPr.plan(), Optional.of(new Errors(Map.of()))), FactKind.NEW_COMPILE_ERROR)
                        .title())
                .isEqualTo("no compile errors at the head that the merge-base does not have");
    }

    @Test
    void withoutCompileErrorsTheFactSaysSo() {
        PrFixture pr = SavePerOrgPr.pr();
        Fact fact = only(pack(pr, SavePerOrgPr.plan(), Optional.empty()), FactKind.NEW_COMPILE_ERROR);
        assertThat(fact.title()).isEqualTo("compile errors not available from this index");
    }

    @Test
    void anIndexNotReadyGivesFactsSayingSoNeverEmptyOnes() throws Exception {
        PrFixture pr = new PrFixture(Map.of("a.java", "a\n"), Map.of("a.java", "b\n"));
        pr.facts.at(pr.base);
        PlanReport report = Plans.build(pr);

        FactsPack pack = pack(pr, report, Optional.empty());

        assertThat(pack.facts()).hasSize(8);
        for (Fact f : pack.facts()) {
            if (f.kind() == FactKind.RISK) {
                assertThat(f.title()).startsWith("risk order: U1");
                continue;
            }
            assertThat(f.title()).as(f.kind().name()).contains("the head index is not indexed");
            assertThat(Goldens.MAPPER.readTree(f.payloadJson()).get("available").asBoolean())
                    .isFalse();
        }
    }

    @Test
    void untestedMethodsAreNamedAndTestsCounted() {
        FactsPack pack = pack(SavePerOrgPr.pr(), SavePerOrgPr.plan(), Optional.empty());

        assertThat(only(pack, FactKind.TEST_REACH).title()).isEqualTo("3 of 10 changed methods reached by tests");
        assertThat(only(pack, FactKind.UNTESTED_SYMBOL).title())
                .isEqualTo("7 changed methods no test reaches: CommonFetchers#sync, CommonFetchers#logFailure,"
                        + " ExperimentFetcher#save and 4 more");
        assertThat(only(pack, FactKind.ENTRY_POINT_REACHED).title())
                .contains("3 entry points reached")
                .contains("CommonFetchers#sync affects every GraphQL field it wraps (571)");
        assertThat(only(pack, FactKind.CHANGED_SYMBOL).title())
                .isEqualTo("16 changed symbols, most called ExperimentService#save (3 direct callers)");
    }

    @Test
    void anErrorInARenamedFileIsMatchedAtItsMergeBasePath() throws Exception {
        PrFixture pr = SavePerOrgPr.pr();
        PlanReport plan = SavePerOrgPr.plan();
        ChangedFile renamed = new ChangedFile(
                RepoPath.of("b/New.java"),
                Optional.of(RepoPath.of("a/Old.java")),
                ChangeType.RENAMED,
                new Layer("services", 2.0, false, false),
                true,
                true,
                List.of(),
                List.of());
        PlanReport report = new PlanReport(
                plan.plan(),
                plan.units(),
                new ChangeSet(
                        plan.changes().base(),
                        plan.changes().head(),
                        IndexAvailability.READY,
                        IndexAvailability.READY,
                        List.of(renamed),
                        List.of()),
                plan.impact());
        Errors errors = new Errors(
                Map.of(pr.base, List.of(error("a/Old.java", 3, "m")), pr.head, List.of(error("b/New.java", 9, "m"))));

        Fact fact = only(pack(pr, report, Optional.of(errors)), FactKind.NEW_COMPILE_ERROR);

        assertThat(Goldens.MAPPER.readTree(fact.payloadJson()).get("count").asInt())
                .isZero();
    }

    @Test
    void errorsPastTheLimitSayAtLeast() throws Exception {
        PrFixture pr = SavePerOrgPr.pr();
        List<CompileError> many = new ArrayList<>();
        for (int i = 0; i < 5_001; i++) {
            many.add(error(SavePerOrgPr.S, i + 1, "e" + i));
        }
        Errors errors = new Errors(Map.of(pr.head, many));

        Fact fact = only(pack(pr, SavePerOrgPr.plan(), Optional.of(errors)), FactKind.NEW_COMPILE_ERROR);
        JsonNode payload = Goldens.MAPPER.readTree(fact.payloadJson());

        assertThat(fact.title()).startsWith("at least 5000 compile errors");
        assertThat(payload.get("truncated").asBoolean()).isTrue();
        assertThat(payload.get("errors").size()).isEqualTo(50);
    }
}
