package dev.joao.skeptic.app.api.units;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.EdgeProvenance;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Signal;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import dev.joao.skeptic.core.plan.StorySource;
import dev.joao.skeptic.core.plan.VerifierVerdict;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.analyse.AnalysedPlan;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /api/prs/{n}/units} over the real wiring, the workspace repository in memory and plans stored as the
 * analyse job stores them, every response validated against the contract. The PR is synced at {@code head}, then at
 * {@code head2}, which changes {@code SERVICE} line 27 again.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({GateHandlerConfig.class, WorkspaceFixture.Beans.class})
class UnitsApiTest {

    private static final String UNITS = "/api/prs/{n}/units";
    private static final Instant FIRST = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant SECOND = Instant.parse("2026-12-02T10:00:00Z");

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    StoredPlans plans;

    @Autowired
    SubmissionSink sink;

    @Autowired
    FindingQuery findings;

    @Autowired
    JobQueue queue;

    @Autowired
    UlidGenerator ids;

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
    }

    @Test
    void theLatestHeadsPlanIsServedWithEveryFieldAndItsFindingsJoined() {
        int pr = 8810;
        synced(pr);
        store(pr, "head2", Set.of("U2"), IndexAvailability.READY, true);
        String inU1 = submit(pr, "head2", "W1", 5);
        String inU2 = submit(pr, "head2", "W2", 21);
        submit(pr, "head2", "W3", 27);

        JsonNode plan = ok(pr, "");

        assertThat(plan.get("pr").asInt()).isEqualTo(pr);
        assertThat(plan.get("head").asString()).isEqualTo(sha("head2").hex());
        JsonNode u1 = plan.get("units").get(0);
        JsonNode u2 = plan.get("units").get(1);
        assertThat(u1.get("id").asString()).isEqualTo("U1");
        assertThat(strings(u1.get("findings"))).containsExactly(inU1);
        assertThat(strings(u2.get("findings"))).containsExactly(inU2);
        assertThat(u1.get("symbolsKnown").asBoolean()).isTrue();
        assertThat(u2.get("symbolsKnown").asBoolean())
                .as("a unit holding a file the index skipped")
                .isFalse();
        assertThat(u1.get("symbols").get(0).asString()).isEqualTo("a.Service#run()");
        assertThat(u1.get("paths").get(0).asString()).isEqualTo(SERVICE);
        assertThat(u1.get("bundle").get("symbols").get(0).get("startLine").asInt())
                .as("the bundle is an object, not a string")
                .isEqualTo(1);
        assertThat(u1.has("bundleJson")).isFalse();
        assertThat(u1.get("signals").get(0).get("line").asInt()).isEqualTo(5);
        assertThat(u2.get("signals").get(0).has("line"))
                .as("absent values are left out")
                .isFalse();
        assertThat(plan.get("signals").get(0).get("kind").asString()).isEqualTo("pr-wide");
        assertThat(plan.get("pendingDecisions").get(0).asString()).isEqualTo("Keep the cache");
        assertThat(plan.get("verdicts").get(0).get("findingId").asString()).isEqualTo(pr + "-W1");
        JsonNode story = plan.get("stories").get(0);
        assertThat(story.get("entryPoint").get("kind").asString()).isEqualTo("REST");
        assertThat(story.get("tree").get(1).get("parent").asInt()).isZero();
        assertThat(story.get("tree").get(0).has("parent")).isFalse();
    }

    @Test
    void anOlderHeadsPlanIsServedWithItsOwnHeadAndFindingsCarriedToIt() {
        int pr = 8811;
        synced(pr);
        store(pr, "head", Set.of(), IndexAvailability.READY, false);
        // Submitted at head2: line 5 has the same text at head, line 27 does not
        String carried = submit(pr, "head2", "W1", 5);
        submit(pr, "head2", "W2", 27);

        for (String query : List.of(
                "", "?head=" + sha("head2").hex(), "?head=" + sha("head").hex())) {
            JsonNode plan = ok(pr, query);

            assertThat(plan.get("head").asString())
                    .as(query)
                    .isEqualTo(sha("head").hex());
            assertThat(strings(plan.get("units").get(0).get("findings")))
                    .as(query)
                    .containsExactly(carried);
            assertThat(plan.get("units").get(1).get("findings")).as(query).isEmpty();
        }
    }

    @Test
    void theHeadsOwnPlanComesBeforeAnOlderOne() {
        int pr = 8812;
        synced(pr);
        store(pr, "head", Set.of(), IndexAvailability.READY, false);
        store(pr, "head2", Set.of(), IndexAvailability.READY, false);

        assertThat(ok(pr, "").get("head").asString()).isEqualTo(sha("head2").hex());
        assertThat(ok(pr, "?head=" + sha("head").hex()).get("head").asString())
                .isEqualTo(sha("head").hex());
    }

    @Test
    void aNewerHeadsPlanIsNeverServedForAnOlderHead() {
        int pr = 8813;
        synced(pr);
        store(pr, "head2", Set.of(), IndexAvailability.READY, false);

        JsonNode problem = notFound(pr, "?head=" + sha("head").hex());

        assertThat(problem.get("code").asString()).isEqualTo(UnitsProblems.PLAN_NOT_FOUND);
    }

    @Test
    void aPlanBuiltWithoutAnIndexKnowsNoUnitsSymbols() {
        int pr = 8814;
        synced(pr);
        store(pr, "head2", Set.of(), IndexAvailability.FAILED, false);

        JsonNode units = ok(pr, "").get("units");

        assertThat(units).isNotEmpty();
        assertThat(units)
                .allSatisfy(u -> assertThat(u.get("symbolsKnown").asBoolean()).isFalse());
    }

    @Test
    void noPlanIsPlanNotFoundWithTheLatestAnalyseJob() {
        int pr = 8815;
        synced(pr);
        // A head the PR never synced: the job fails NO_SNAPSHOT
        Job older = queue.enqueue(new EnqueueRequest(
                JobType.ANALYSE, OptionalInt.of(pr), sha("tip").hex(), "{}", JobPriority.USER));
        await(
                "the first analyse to end",
                () -> queue.findById(older.id()).orElseThrow().status().isTerminal());
        Job latest = queue.enqueue(new EnqueueRequest(
                JobType.ANALYSE, OptionalInt.of(pr), sha("other").hex(), "{}", JobPriority.USER));
        await(
                "the analyse to end",
                () -> queue.findById(latest.id()).orElseThrow().status().isTerminal());
        Job ended = queue.findById(latest.id()).orElseThrow();

        JsonNode problem = notFound(pr, "");

        assertThat(problem.get("code").asString()).isEqualTo(UnitsProblems.PLAN_NOT_FOUND);
        JsonNode analyse = problem.get("analyse");
        assertThat(analyse.get("id").asString()).isEqualTo(latest.id().value());
        assertThat(analyse.get("status").asString()).isEqualTo(ended.status().name());
        assertThat(analyse.get("head").asString()).isEqualTo(sha("other").hex());
        assertThat(analyse.get("error").asString()).isEqualTo(ended.error().orElseThrow());
        assertThat(analyse.get("error").asString()).contains("NO_SNAPSHOT");
    }

    @Test
    void noPlanAndNoAnalyseJobIsPlanNotFoundAlone() {
        int pr = 8816;
        synced(pr);
        // Another PR's analyse job is not this PR's
        Job other = queue.enqueue(new EnqueueRequest(
                JobType.ANALYSE, OptionalInt.of(8899), sha("tip").hex(), "{}", JobPriority.USER));
        await(
                "the analyse to end",
                () -> queue.findById(other.id()).orElseThrow().status().isTerminal());

        JsonNode problem = notFound(pr, "");

        assertThat(problem.get("code").asString()).isEqualTo(UnitsProblems.PLAN_NOT_FOUND);
        assertThat(problem.has("analyse")).isFalse();
    }

    @Test
    void aPrNeverSyncedIsPrNotSynced() {
        for (String n : List.of("8898", "0", "abc")) {
            Api.Response response = api.get(UNITS, "/api/prs/" + n + "/units");

            assertThat(response.status()).as(n).isEqualTo(404);
            assertThat(response.json().get("code").asString()).as(n).isEqualTo(UnitsProblems.PR_NOT_SYNCED);
        }
    }

    @Test
    void aHeadThePrNeverSyncedIsANotFoundWithoutACode() {
        int pr = 8817;
        synced(pr);
        store(pr, "head2", Set.of(), IndexAvailability.READY, false);

        for (String head : List.of(sha("other").hex(), sha("base").hex(), "xyz")) {
            JsonNode problem = notFound(pr, "?head=" + head);

            assertThat(problem.has("code")).as(head).isFalse();
        }
    }

    @Test
    void findingsAreJoinedWhenServedNeverStored() {
        int pr = 8818;
        synced(pr);
        store(pr, "head2", Set.of(), IndexAvailability.READY, false);
        assertThat(ok(pr, "").get("units").get(0).get("findings")).isEmpty();

        String added = submit(pr, "head2", "W1", 5);

        assertThat(strings(ok(pr, "").get("units").get(0).get("findings"))).containsExactly(added);
        assertThat(plans.analysed(PrNumber.of(pr), sha("head2"))
                        .orElseThrow()
                        .plan()
                        .units()
                        .get(0)
                        .bundleJson())
                .doesNotContain(added);
    }

    // ------------------------------------------------------------------ helpers

    private void synced(int pr) {
        snapshots.save(WorkspaceFixture.snapshot(pr, "head", FIRST));
        snapshots.save(WorkspaceFixture.snapshot(pr, "head2", SECOND));
    }

    /** Two units over {@code SERVICE}: U1 the symbol at lines 1 to 10, U2 the hunk adding lines 21 and 22. */
    private void store(int pr, String head, Set<String> filesWithoutSymbols, IndexAvailability base, boolean rich) {
        SymbolId run = SymbolId.of("a.Service#run()");
        RepoPath service = RepoPath.of(SERVICE);
        ReviewUnit u1 = new ReviewUnit(
                "U1",
                1,
                3.5,
                "Service.run",
                List.of(run),
                List.of(service),
                List.of(new Signal("broad-catch", Optional.of(run), Optional.of(service), OptionalInt.of(5), "m", 1)),
                "{\"id\":\"U1\",\"kind\":\"MEMBER\",\"symbols\":[{\"id\":\"a.Service#run()\",\"kind\":\"METHOD\","
                        + "\"changeKinds\":[\"body\"],\"path\":\"" + SERVICE + "\",\"startLine\":1,\"endLine\":10,"
                        + "\"side\":\"HEAD\"}],\"hunks\":[]}");
        ReviewUnit u2 = new ReviewUnit(
                "U2",
                2,
                1.25,
                "Service lines",
                List.of(),
                List.of(service),
                List.of(new Signal("todo", Optional.empty(), Optional.of(service), OptionalInt.empty(), "m", 0.5)),
                "{\"id\":\"U2\",\"kind\":\"FILES\",\"hunks\":[{\"path\":\"" + SERVICE + "\",\"header\":"
                        + "\"@@ -20,1 +20,3 @@\",\"baseStart\":20,\"baseCount\":1,\"headStart\":20,\"headCount\":3,"
                        + "\"lines\":[\" a\",\"+b\",\"+c\"]}],\"notes\":[\"symbols unknown\"]}");
        List<Story> stories = rich ? List.of(story(run)) : List.of();
        Plan plan = new Plan(
                PrNumber.of(pr),
                sha(head),
                List.of(u1, u2),
                rich
                        ? List.of(new Signal(
                                "pr-wide", Optional.empty(), Optional.empty(), OptionalInt.empty(), "wide", 0.25))
                        : List.of(),
                rich ? List.of("Keep the cache") : List.of(),
                stories,
                rich ? List.of(new VerifierVerdict(pr + "-W1", "REJECTED", "no")) : List.of());
        plans.save(new AnalysedPlan(
                plan, sha("base"), base, IndexAvailability.READY, JobId.of(ids.next()), FIRST, filesWithoutSymbols));
    }

    private static Story story(SymbolId run) {
        SymbolId endpoint = SymbolId.of("a.Controller#get()");
        return new Story(
                "S1",
                1,
                Story.Kind.ENTRY_POINT,
                "GET /a",
                Optional.of(new EntryPointFact(endpoint, EntryPointKind.REST, "GET /a", false, Map.of("path", "/a"))),
                Optional.empty(),
                StorySource.INDEX,
                List.of(run),
                List.of("U1"),
                3.5,
                List.of(
                        new StoryNode(
                                0,
                                OptionalInt.empty(),
                                StoryNode.Kind.ENTRY_POINT,
                                Optional.of(endpoint),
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
                                StoryNode.Kind.CALL,
                                Optional.of(run),
                                "run",
                                true,
                                List.of("body"),
                                Optional.of("U1"),
                                Optional.of(EdgeProvenance.RESOLVED),
                                Optional.empty(),
                                List.of(),
                                OptionalInt.empty(),
                                false)),
                List.of(),
                true,
                List.of());
    }

    /** Submits a DRAFT finding on a head line of {@code SERVICE}, and answers its key. */
    private String submit(int pr, String head, String id, int line) {
        WorkspaceFixture.submit(sink, JobId.of(ids.next()), pr, head, id, SERVICE, Side.HEAD, line);
        return findings.findings(PrNumber.of(pr)).stream()
                .filter(f -> f.fileId().map(Object::toString).orElse("").equals(pr + "-" + id))
                .map(FindingView::key)
                .findFirst()
                .orElseThrow()
                .value();
    }

    private JsonNode ok(int pr, String query) {
        Api.Response response = api.get(UNITS, "/api/prs/" + pr + "/units" + query);
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json();
    }

    private JsonNode notFound(int pr, String query) {
        Api.Response response = api.get(UNITS, "/api/prs/" + pr + "/units" + query);
        assertThat(response.status()).as(response.body()).isEqualTo(404);
        assertThat(response.contentType()).startsWith("application/problem+json");
        return response.json();
    }

    private static List<String> strings(JsonNode array) {
        return array.valueStream().map(JsonNode::asString).toList();
    }
}
