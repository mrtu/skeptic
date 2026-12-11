package dev.joao.skeptic.workflows.analyse;

import static dev.joao.skeptic.workflows.analyse.AnalyseHarness.GREET;
import static dev.joao.skeptic.workflows.analyse.AnalyseHarness.PR;
import static dev.joao.skeptic.workflows.analyse.AnalyseHarness.WAVE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.index.entry.EntryPointCheck;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.overlay.read.OverlaySurface;
import dev.joao.skeptic.workflows.internal.analyse.AnalyseJson;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The analyse handler over a PR in memory: every stage, the stored plan and facts, a restart after each stage, a second
 * analyse of the same head, the index not ready, a failed index, and each refusal.
 */
class AnalyseHandlerTest {
    private final AnalyseHarness h = new AnalyseHarness();

    @AfterEach
    void tearDown() {
        h.close();
    }

    @Test
    void analysesTheHeadThroughEveryStageAndStoresThePlanInRiskOrderAndTheFacts() throws Exception {
        AnalyseContext context = new AnalyseContext();
        JobId job = h.job(h.head);

        h.handler().handle(job, "{}", context);

        assertThat(h.ran).containsExactlyElementsOf(AnalyseHandler.STAGES);
        assertThat(context.stages().keySet()).containsExactlyElementsOf(AnalyseHandler.STAGES);
        AnalysedPlan analysed = h.plans().analysed(PR, h.head).orElseThrow();
        assertThat(analysed.indexAvailable()).isTrue();
        assertThat(analysed.mergeBase()).isEqualTo(h.base);
        assertThat(analysed.job()).isEqualTo(job);
        assertThat(analysed.analysedAt()).isEqualTo(AnalyseHarness.NOW);
        Plan plan = analysed.plan();
        assertThat(plan.pr()).isEqualTo(PR);
        assertThat(plan.head()).isEqualTo(h.head);
        assertThat(plan.units()).isNotEmpty();
        assertThat(plan.units())
                .extracting(ReviewUnit::position)
                .containsExactly(range(plan.units().size()));
        assertThat(plan.units()).extracting(ReviewUnit::risk).isSortedAccordingTo((a, b) -> Double.compare(b, a));
        ReviewUnit wave = plan.units().stream()
                .filter(u -> u.symbols().contains(SymbolId.of(WAVE)))
                .findFirst()
                .orElseThrow();
        JsonNode bundle = AnalyseJson.mapper().readTree(wave.bundleJson());
        assertThat(bundle.get("id").asString()).isEqualTo(wave.id());
        assertThat(bundle.toString()).contains("GET /hello");
        assertThat(plan.units()).anySatisfy(u -> assertThat(u.paths()).contains(RepoPath.of("README.md")));
        assertThat(plan.stories()).extracting(Story::kind).contains(Story.Kind.ENTRY_POINT, Story.Kind.NOT_ON_PATH);
        assertThat(plan.stories().getFirst().title()).isEqualTo("GET /hello");

        FactsPack pack = h.facts.at(PR, h.head).orElseThrow();
        assertThat(pack.mergeBase()).isEqualTo(h.base);
        assertThat(pack.facts())
                .extracting(Fact::kind)
                .contains(
                        FactKind.SIZE,
                        FactKind.FILE_CLASS,
                        FactKind.CHANGED_SYMBOL,
                        FactKind.TEST_REACH,
                        FactKind.CHANGE_KIND,
                        FactKind.ENTRY_POINT_REACHED,
                        FactKind.GRAPH_DIFF,
                        FactKind.RISK);
        assertThat(pack.facts()).extracting(Fact::id).doesNotHaveDuplicates();
        assertThat(pack.facts().getFirst().id()).isEqualTo("F1");
        assertThat(lastOutcome(job)).startsWith("SUCCEEDED: ANALYSED: PR 101 at " + h.head.shortHex());
        assertThat(h.events.types(job))
                .containsSubsequence(
                        "analyse-stage",
                        "analyse-stage",
                        "analyse-stage",
                        "analyse-stage",
                        "analyse-stage",
                        "analyse-outcome");
    }

    @Test
    void aRestartAfterEachStageRunsOnlyTheStagesNotComplete() throws Exception {
        Plan clean;
        try (AnalyseHarness first = new AnalyseHarness()) {
            first.handler().handle(first.job(first.head), "{}", new AnalyseContext());
            clean = first.plans().plan(PR, first.head).orElseThrow();
        }
        for (int crash = 0; crash < AnalyseHandler.STAGES.size(); crash++) {
            String failing = AnalyseHandler.STAGES.get(crash);
            try (AnalyseHarness run = new AnalyseHarness()) {
                AnalyseHandler dies = run.handler(stage -> {
                    if (stage.equals(failing)) {
                        throw new IllegalStateException("the app stopped during " + stage);
                    }
                });
                JobId job = run.job(run.head);
                assertThatThrownBy(() -> dies.handle(job, "{}", new AnalyseContext()))
                        .as(failing)
                        .hasMessageContaining("the app stopped");
                assertThat(run.ran).as(failing).containsExactlyElementsOf(AnalyseHandler.STAGES.subList(0, crash + 1));

                run.ran.clear();
                AnalyseContext resumed = new AnalyseContext();
                run.handler().handle(job, "{}", resumed);

                assertThat(run.ran)
                        .as("after a stop in " + failing)
                        .containsExactlyElementsOf(AnalyseHandler.STAGES.subList(crash, AnalyseHandler.STAGES.size()));
                assertThat(resumed.stages().keySet()).containsExactlyElementsOf(AnalyseHandler.STAGES);
                assertThat(run.plans().plan(PR, run.head).orElseThrow())
                        .as(failing)
                        .isEqualTo(clean);
                assertThat(run.facts.at(PR, run.head)).isPresent();
            }
        }
    }

    @Test
    void aSecondAnalyseOfTheSameHeadDoesNothing() throws Exception {
        h.handler().handle(h.job(h.head), "{}", new AnalyseContext());
        FactsPack first = h.facts.at(PR, h.head).orElseThrow();
        Plan plan = h.plans().plan(PR, h.head).orElseThrow();
        h.ran.clear();
        h.clock.advance(Duration.ofMinutes(5));

        JobId again = h.job(h.head);
        AnalyseContext context = new AnalyseContext();
        h.handler().handle(again, "{}", context);

        assertThat(h.ran).isEmpty();
        assertThat(context.stages().keySet()).containsExactlyElementsOf(AnalyseHandler.STAGES);
        assertThat(h.facts.at(PR, h.head)).contains(first);
        assertThat(h.plans().analysed(PR, h.head).orElseThrow().analysedAt()).isEqualTo(AnalyseHarness.NOW);
        assertThat(h.plans().plan(PR, h.head)).contains(plan);
        assertThat(lastOutcome(again)).startsWith("SUCCEEDED: ALREADY_DONE");
        assertThat(h.events.types(again)).doesNotContain("analyse-stage");
    }

    @Test
    void anIndexNotReadyEndsTheJobAndAsksForAnIndexNobodyAskedFor() throws Exception {
        h.pending(h.head, IndexAvailability.NOT_INDEXED, false);
        h.pending(h.base, IndexAvailability.INDEXING, true);
        JobId job = h.job(h.head);

        assertThatThrownBy(() -> h.handler().handle(job, "{}", new AnalyseContext()))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.FAILED);
                    assertThat(e.outcome().reason())
                            .startsWith("INDEX_NOT_READY: the merge-base " + h.base.shortHex())
                            .contains("the head " + h.head.shortHex() + ": it is being indexed");
                });

        assertThat(h.requested).containsExactly(h.head);
        assertThat(h.ran).isEmpty();
        assertThat(h.plans().plan(PR, h.head)).isEmpty();
        assertThat(h.facts.at(PR, h.head)).isEmpty();
        assertThat(lastOutcome(job)).startsWith("FAILED: INDEX_NOT_READY");

        // Once both land, the analysis runs
        h.ready(h.head);
        h.ready(h.base);
        h.handler().handle(h.job(h.head), "{}", new AnalyseContext());
        assertThat(h.plans().analysed(PR, h.head).orElseThrow().indexAvailable())
                .isTrue();
    }

    @Test
    void aHeadThatIsItsOwnMergeBaseAsksForItsIndexOnce() {
        h.snapshots.save(new dev.joao.skeptic.core.pr.PrSnapshot(
                PR,
                "t",
                "a",
                "u",
                "master",
                h.base,
                h.base,
                h.base,
                AnalyseHarness.NOW,
                h.snapshots.at(PR, h.head).orElseThrow().context()));
        h.pending(h.base, IndexAvailability.NOT_INDEXED, false);

        assertThatThrownBy(() -> h.handler().handle(h.job(h.base), "{}", new AnalyseContext()))
                .isInstanceOf(JobOutcomeException.class);

        assertThat(h.requested).containsExactly(h.base);
    }

    @Test
    void aFailedIndexGivesAPlanMarkedIndexUnavailableThenTheReadyIndexAFullOne() throws Exception {
        h.failed(h.head);
        JobId job = h.job(h.head);

        h.handler().handle(job, "{}", new AnalyseContext());

        AnalysedPlan analysed = h.plans().analysed(PR, h.head).orElseThrow();
        assertThat(analysed.indexAvailable()).isFalse();
        assertThat(analysed.baseIndex()).isEqualTo(IndexAvailability.READY);
        assertThat(analysed.headIndex()).isEqualTo(IndexAvailability.FAILED);
        assertThat(h.plans().of(PR, h.head).orElseThrow().available()).isFalse();
        assertThat(analysed.plan().units())
                .isNotEmpty()
                .allSatisfy(u -> assertThat(u.symbols()).isEmpty());
        assertThat(analysed.plan().units())
                .flatExtracting(ReviewUnit::paths)
                .contains(RepoPath.of(AnalyseHarness.HELLO), RepoPath.of("README.md"));
        FactsPack pack = h.facts.at(PR, h.head).orElseThrow();
        assertThat(pack.facts())
                .filteredOn(f -> f.kind() == FactKind.CHANGED_SYMBOL)
                .singleElement()
                .satisfies(f -> assertThat(f.payloadJson()).contains("\"available\":false"));
        assertThat(pack.facts()).extracting(Fact::kind).contains(FactKind.SIZE);
        assertThat(lastOutcome(job)).contains("without the index (ready/failed)");

        // A new index of the head that is ready: the stages run again, with it
        h.ready(h.head);
        h.ran.clear();
        h.handler().handle(h.job(h.head), "{}", new AnalyseContext());

        assertThat(h.ran).containsExactlyElementsOf(AnalyseHandler.STAGES);
        AnalysedPlan full = h.plans().analysed(PR, h.head).orElseThrow();
        assertThat(full.indexAvailable()).isTrue();
        assertThat(full.plan().units()).anySatisfy(u -> assertThat(u.symbols()).contains(SymbolId.of(WAVE)));
    }

    @Test
    void theCrossChecksAreFactsOfTheHead() throws Exception {
        h.schemaCheck = Optional.of(new EntryPointCheck(
                1,
                List.of(
                        new EntryPointCheck.CheckedField(
                                EntryPointCheck.Status.MATCHED,
                                "Query",
                                "hello",
                                RepoPath.of("schema/a.graphqls"),
                                2,
                                Optional.of(SymbolId.of(GREET))),
                        new EntryPointCheck.CheckedField(
                                EntryPointCheck.Status.NO_RESOLVER,
                                "Query",
                                "gone",
                                RepoPath.of("schema/a.graphqls"),
                                3,
                                Optional.empty()))));
        h.surfaces = Optional.of(List.of(
                new OverlaySurface.Route("io", Optional.of("GET"), "/hello", RepoPath.of(AnalyseHarness.HELLO), 4),
                new OverlaySurface.Route("io", Optional.empty(), "/bye", RepoPath.of(AnalyseHarness.HELLO), 9)));

        h.handler().handle(h.job(h.head), "{}", new AnalyseContext());

        List<Fact> checks = h.facts.at(PR, h.head).orElseThrow().facts().stream()
                .filter(f -> f.payloadJson().contains("\"check\""))
                .toList();
        assertThat(checks).hasSize(2).allSatisfy(f -> assertThat(f.commit()).isEqualTo(h.head));
        assertThat(checks.get(0).title())
                .isEqualTo("GraphQL schema check at the head: 1 root fields matched, 1 schema fields without a"
                        + " resolver, 0 resolvers without a schema field");
        assertThat(checks.get(0).payloadJson()).contains("Query.gone").contains("schema/a.graphqls:3");
        assertThat(checks.get(1).title())
                .isEqualTo("Overlay surface check at the head: 1 of 2 surfaces without an entry point, 0 entry"
                        + " points without a surface");
        assertThat(checks.get(1).payloadJson()).contains("ANY /bye");
    }

    @Test
    void aStoredStageThatNoLongerReadsRunsAgain() throws Exception {
        h.handler().handle(h.job(h.head), "{}", new AnalyseContext());
        Plan clean = h.plans().plan(PR, h.head).orElseThrow();
        h.db.jdbc()
                .sql("UPDATE analyse_stage SET payload_json = '{' WHERE stage = 'impact'")
                .update();
        h.db.jdbc()
                .sql("DELETE FROM analyse_stage WHERE stage IN ('plan', 'facts')")
                .update();
        h.ran.clear();

        h.handler().handle(h.job(h.head), "{}", new AnalyseContext());

        assertThat(h.ran).containsExactly("impact", "plan", "facts");
        assertThat(h.plans().plan(PR, h.head)).contains(clean);
    }

    @Test
    void aPlanStageWhosePlanWentRunsAgain() throws Exception {
        h.handler().handle(h.job(h.head), "{}", new AnalyseContext());
        h.db.jdbc().sql("DELETE FROM review_unit").update();
        h.db.jdbc().sql("DELETE FROM analyse_plan").update();
        h.db.jdbc().sql("DELETE FROM analyse_stage WHERE stage = 'facts'").update();
        h.ran.clear();

        h.handler().handle(h.job(h.head), "{}", new AnalyseContext());

        assertThat(h.ran).containsExactly("plan", "facts");
        assertThat(h.plans().plan(PR, h.head)).isPresent();
    }

    @Test
    void aHeadWhosePlanWentIsNotAlreadyDoneThoughItsStagesAre() throws Exception {
        h.handler().handle(h.job(h.head), "{}", new AnalyseContext());
        Plan clean = h.plans().plan(PR, h.head).orElseThrow();
        h.db.jdbc().sql("DELETE FROM review_unit").update();
        h.db.jdbc().sql("DELETE FROM analyse_plan").update();
        h.ran.clear();
        JobId again = h.job(h.head);

        h.handler().handle(again, "{}", new AnalyseContext());

        assertThat(h.ran).containsExactly("plan");
        assertThat(h.plans().plan(PR, h.head)).contains(clean);
        assertThat(lastOutcome(again)).startsWith("SUCCEEDED: ANALYSED");
    }

    @Test
    void aUnitHoldingAJavaFileTheIndexSkippedIsFlaggedSymbolsUnknown() throws Exception {
        CommitSha skipped = h.git.sha("skipped");
        h.snapshot(skipped);

        h.handler().handle(h.job(skipped), "{}", new AnalyseContext());

        AnalysedPlan analysed = h.plans().analysed(PR, skipped).orElseThrow();
        assertThat(analysed.indexAvailable()).isTrue();
        ReviewUnit gen = analysed.plan().units().stream()
                .filter(u -> u.paths().contains(RepoPath.of(AnalyseHarness.GENERATED)))
                .findFirst()
                .orElseThrow();
        assertThat(analysed.filesWithoutSymbols()).containsExactly(gen.id());
        assertThat(analysed.symbolsKnown(gen)).isFalse();
        assertThat(analysed.plan().units())
                .filteredOn(u -> !u.id().equals(gen.id()))
                .isNotEmpty()
                .allSatisfy(u -> assertThat(analysed.symbolsKnown(u)).as(u.id()).isTrue());

        // The plan of the head proper: every unit knows its symbols
        h.handler().handle(h.job(h.head), "{}", new AnalyseContext());
        AnalysedPlan clean = h.plans().analysed(PR, h.head).orElseThrow();
        assertThat(clean.filesWithoutSymbols()).isEmpty();
    }

    @Test
    void everyUnitOfAPlanBuiltWithoutTheIndexHasItsSymbolsUnknown() throws Exception {
        h.failed(h.head);

        h.handler().handle(h.job(h.head), "{}", new AnalyseContext());

        AnalysedPlan analysed = h.plans().analysed(PR, h.head).orElseThrow();
        assertThat(analysed.plan().units())
                .isNotEmpty()
                .allSatisfy(u -> assertThat(analysed.symbolsKnown(u)).isFalse());
    }

    @Test
    void aJobWithoutAHeadAnalysesTheLatestSnapshot() throws Exception {
        h.handler().handle(h.job(Optional.empty()), "", new AnalyseContext());

        assertThat(h.plans().plan(PR, h.head)).isPresent();
    }

    @Test
    void aCancelledJobStartsNoStage() throws Exception {
        AnalyseContext context = new AnalyseContext();
        context.cancel();
        JobId job = h.job(h.head);

        h.handler().handle(job, "{}", context);

        assertThat(h.ran).isEmpty();
        assertThat(context.stages()).isEmpty();
        assertThat(h.plans().plan(PR, h.head)).isEmpty();
        assertThat(h.events.types(job)).doesNotContain("analyse-outcome");
    }

    @Test
    void eachRefusalEndsTheJobFailedWithItsCode() {
        assertFailed(h.job(h.head), "{\"x\":1}", "INVALID_PARAMS: the analyse job takes no params");
        assertFailed(JobId.of("01JDXANA999999999999999999"), "{}", "JOB_NOT_FOUND");
        assertFailed(h.job(JobType.ANALYSE, OptionalInt.empty(), Optional.of(h.head.hex()), "{}"), "{}", "NO_PR");
        assertFailed(
                h.job(JobType.ANALYSE, OptionalInt.of(PR.value()), Optional.of("not-a-sha"), "{}"),
                "{}",
                "INVALID_PARAMS: the job's head is not a commit");
        assertFailed(
                h.job(h.git.sha("next")),
                "{}",
                "NO_SNAPSHOT: PR 101 has no snapshot at " + h.git.sha("next").shortHex());
        assertFailed(
                h.job(JobType.ANALYSE, OptionalInt.of(202), Optional.empty(), "{}"),
                "{}",
                "NO_SNAPSHOT: PR 202 has no snapshot");
        assertThat(h.ran).isEmpty();
    }

    @Test
    void theHandlerIsDeterministicWithItsStages() {
        AnalyseHandler handler = h.handler();
        assertThat(handler.isDeterministic()).isTrue();
        assertThat(handler.stages()).containsExactly("changes", "impact", "signals", "plan", "facts");
    }

    private void assertFailed(JobId job, String params, String reason) {
        assertThatThrownBy(() -> h.handler().handle(job, params, new AnalyseContext()))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.FAILED);
                    assertThat(e.outcome().reason()).startsWith(reason);
                });
        assertThat(lastOutcome(job))
                .isEqualTo("FAILED: "
                        + h.events.events().stream()
                                .filter(e -> e.job().equals(job))
                                .reduce((a, b) -> b)
                                .map(JobEvent::summary)
                                .orElseThrow()
                                .substring("FAILED: ".length()));
        assertThat(lastOutcome(job)).startsWith("FAILED: " + reason);
    }

    private String lastOutcome(JobId job) {
        return h.events.events().stream()
                .filter(e -> e.job().equals(job) && e.type().equals("analyse-outcome"))
                .reduce((a, b) -> b)
                .map(JobEvent::summary)
                .orElseThrow();
    }

    private static Integer[] range(int n) {
        Integer[] out = new Integer[n];
        for (int i = 0; i < n; i++) {
            out[i] = i + 1;
        }
        return out;
    }
}
