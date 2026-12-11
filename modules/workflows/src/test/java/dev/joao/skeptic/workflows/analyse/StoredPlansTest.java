package dev.joao.skeptic.workflows.analyse;

import static dev.joao.skeptic.workflows.analyse.AnalyseHarness.PR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.EdgeProvenance;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Signal;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import dev.joao.skeptic.core.plan.StorySource;
import dev.joao.skeptic.core.plan.VerifierVerdict;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.mcp.plan.PlanTools;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The stored plans (V020): a plan reads back as it was saved, ids and paths as plain strings, older heads kept. */
class StoredPlansTest {
    private static final CommitSha BASE = CommitSha.of("a".repeat(40));
    private static final CommitSha OLD = CommitSha.of("b".repeat(40));
    private static final CommitSha NEW = CommitSha.of("c".repeat(40));
    private static final JobId JOB = JobId.of("01JDXANA000000000000000001");
    private static final Instant AT = Instant.parse("2026-12-11T10:00:00Z");
    private static final SymbolId M = SymbolId.of("a.A#m(int,java.lang.String[])");

    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA);
    private final StoredPlans plans = StoredPlans.sqlite(db.dataSource());

    @AfterEach
    void tearDown() {
        db.close();
    }

    static Plan plan(PrNumber pr, CommitSha head, String title) {
        Signal signal = new Signal(
                "broad-catch", Optional.of(M), Optional.of(RepoPath.of("src/A.java")), OptionalInt.of(3), "m", 1.5);
        Signal wide = new Signal("new-dependency", Optional.empty(), Optional.empty(), OptionalInt.empty(), "d", 0.5);
        EntryPointFact entry = new EntryPointFact(
                SymbolId.of("a.Api#get()"), EntryPointKind.REST, "GET /a", false, Map.of("verb", "GET"));
        Story story = new Story(
                "S1",
                1,
                Story.Kind.ENTRY_POINT,
                "GET /a",
                Optional.of(entry),
                Optional.empty(),
                StorySource.INDEX,
                List.of(M),
                List.of("U1"),
                4.5,
                List.of(
                        new StoryNode(
                                0,
                                OptionalInt.empty(),
                                StoryNode.Kind.ENTRY_POINT,
                                Optional.of(entry.symbol()),
                                "GET /a",
                                false,
                                List.of(),
                                Optional.empty(),
                                Optional.empty(),
                                Optional.empty(),
                                List.of(),
                                OptionalInt.empty(),
                                false),
                        new StoryNode(
                                1,
                                OptionalInt.of(0),
                                StoryNode.Kind.FOLDED,
                                Optional.empty(),
                                "3 calls",
                                false,
                                List.of(),
                                Optional.empty(),
                                Optional.of(EdgeProvenance.BY_NAME),
                                Optional.of(M),
                                List.of(M, SymbolId.of("a.B#n()")),
                                OptionalInt.of(4),
                                true)),
                List.of(),
                true,
                List.of("a note"));
        return new Plan(
                pr,
                head,
                List.of(
                        new ReviewUnit(
                                "U1",
                                1,
                                4.5,
                                title,
                                List.of(M),
                                List.of(RepoPath.of("src/A.java")),
                                List.of(signal),
                                "{\"id\":\"U1\",\"hunks\":[]}"),
                        new ReviewUnit(
                                "U2",
                                2,
                                0.5,
                                "docs",
                                List.of(),
                                List.of(RepoPath.of("README.md")),
                                List.of(),
                                "{\"id\":\"U2\",\"hunks\":[]}")),
                List.of(wide),
                List.of("101-W1 WARNING: \"t\""),
                List.of(story),
                List.of(new VerifierVerdict("101-W2", "REJECTED", "why")));
    }

    private AnalysedPlan analysed(Plan plan, IndexAvailability headIndex, Instant at) {
        return new AnalysedPlan(plan, BASE, IndexAvailability.READY, headIndex, JOB, at);
    }

    @Test
    void aPlanReadsBackAsItWasSaved() {
        Plan plan = plan(PR, NEW, "A#m");
        plans.save(analysed(plan, IndexAvailability.READY, AT));

        assertThat(plans.plan(PR, NEW)).contains(plan);
        AnalysedPlan read = plans.analysed(PR, NEW).orElseThrow();
        assertThat(read).isEqualTo(analysed(plan, IndexAvailability.READY, AT));
        assertThat(read.indexAvailable()).isTrue();
        assertThat(plans.of(PR, NEW)).contains(new PlanTools.PlanIndex("READY", "READY"));
        assertThat(plans.plan(PR, OLD)).isEmpty();
        assertThat(plans.plan(PrNumber.of(102), NEW)).isEmpty();
        assertThat(plans.of(PR, OLD)).isEmpty();
    }

    @Test
    void idsPathsAndShasAreStoredAsPlainStrings() {
        plans.save(analysed(plan(PR, NEW, "A#m"), IndexAvailability.READY, AT));

        Map<String, Object> unit = db.jdbc()
                .sql("SELECT * FROM review_unit WHERE id = 'U1'")
                .query()
                .singleRow();
        assertThat(unit.get("symbols_json")).isEqualTo("[\"" + M.value() + "\"]");
        assertThat(unit.get("paths_json")).isEqualTo("[\"src/A.java\"]");
        assertThat(unit.get("head_sha")).isEqualTo(NEW.hex());
        assertThat((String) unit.get("signals_json")).contains("\"symbol\":\"" + M.value() + "\"");
        String stories = db.jdbc()
                .sql("SELECT stories_json FROM analyse_plan")
                .query(String.class)
                .single();
        assertThat(stories)
                .contains("\"symbol\":\"a.Api#get()\"")
                .contains("\"via\":\"" + M.value() + "\"")
                .doesNotContain("\"value\"");
    }

    @Test
    void theUnitsWhoseSymbolsAreUnknownReadBack() {
        Plan plan = plan(PR, NEW, "A#m");
        plans.save(new AnalysedPlan(
                plan, BASE, IndexAvailability.READY, IndexAvailability.READY, JOB, AT, java.util.Set.of("U2")));

        AnalysedPlan read = plans.analysed(PR, NEW).orElseThrow();
        assertThat(read.filesWithoutSymbols()).containsExactly("U2");
        assertThat(read.symbolsKnown(plan.units().get(0))).isTrue();
        assertThat(read.symbolsKnown(plan.units().get(1))).isFalse();
        assertThat(db.jdbc()
                        .sql("SELECT files_without_symbols FROM review_unit ORDER BY position")
                        .query(Integer.class)
                        .list())
                .containsExactly(0, 1);
        assertThat(plans.latest(PR).orElseThrow().filesWithoutSymbols()).containsExactly("U2");
    }

    @Test
    void savingTheHeadAgainReplacesItsPlanAndUnits() {
        plans.save(analysed(plan(PR, NEW, "first"), IndexAvailability.FAILED, AT));
        Plan second = new Plan(
                PR,
                NEW,
                List.of(plan(PR, NEW, "second").units().getFirst()),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        plans.save(analysed(second, IndexAvailability.READY, AT.plusSeconds(5)));

        assertThat(plans.plan(PR, NEW)).contains(second);
        assertThat(plans.analysed(PR, NEW).orElseThrow().indexAvailable()).isTrue();
        assertThat(db.jdbc()
                        .sql("SELECT count(*) FROM review_unit")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void theLatestPlanOfAnOlderHeadStaysReadable() {
        plans.save(analysed(plan(PR, OLD, "old"), IndexAvailability.READY, AT));
        assertThat(plans.latest(PR).orElseThrow().plan().head()).isEqualTo(OLD);

        plans.save(analysed(plan(PR, NEW, "new"), IndexAvailability.FAILED, AT.plusSeconds(60)));
        plans.save(analysed(plan(PrNumber.of(7), BASE, "other PR"), IndexAvailability.READY, AT.plusSeconds(120)));

        assertThat(plans.latest(PR).orElseThrow().plan().head()).isEqualTo(NEW);
        assertThat(plans.latest(PR).orElseThrow().indexAvailable()).isFalse();
        assertThat(plans.plan(PR, OLD).orElseThrow().units().getFirst().title()).isEqualTo("old");
        assertThat(plans.latest(PrNumber.of(8))).isEmpty();
    }
}
