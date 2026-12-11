package dev.joao.skeptic.app.api.overlay;

import static dev.joao.skeptic.app.api.overlay.OverlayWorld.DAO_FILE;
import static dev.joao.skeptic.app.api.overlay.OverlayWorld.DAO_SAVE;
import static dev.joao.skeptic.app.api.overlay.OverlayWorld.POST;
import static dev.joao.skeptic.app.api.overlay.OverlayWorld.POSTED_QUESTION;
import static dev.joao.skeptic.app.api.overlay.OverlayWorld.SAVE;
import static dev.joao.skeptic.app.api.overlay.OverlayWorld.SAVED_QUESTION;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.wiring.StoreWiring;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.overlay.ProposalResult;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.overlay.propose.ProposalContext;
import dev.joao.skeptic.overlay.propose.ProposalStatus;
import dev.joao.skeptic.overlay.propose.Proposals;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The overlay proposal endpoints over the real wiring and OVL-2's real store, validating against {@link OverlayWorld}'s
 * synthetic checkout and index, every response checked against the contract. A recording handler stands in for
 * WF-6's {@code OVERLAY_APPLY}. Nothing runs the overlay CLI, git or gh.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(OverlayApiTest.World.class)
class OverlayApiTest {

    private static final String LIST = "/api/overlay/proposals";
    private static final String APPROVE = "/api/overlay/proposals/{id}/approve";
    private static final String REJECT = "/api/overlay/proposals/{id}/reject";
    private static final String EDIT = "/api/overlay/proposals/{id}/edit";
    private static final String REPLACE = "/api/overlay/proposals/{id}/replace";
    private static final String FLOW = "/api/overlay/flow";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AtomicInteger PRS = new AtomicInteger(9100);

    /** The OVERLAY_APPLY jobs the recording handler ran, by params. */
    static final List<String> APPLIED = new CopyOnWriteArrayList<>();

    @TestConfiguration(proxyBeanMethods = false)
    static class World {
        @Bean
        OverlayWorld overlayWorld() {
            return OverlayWorld.inTemporaryDirectory();
        }

        @Bean
        Proposals worldProposals(StoreWiring.MigratedSchema migrated, DataSource dataSource, OverlayWorld world) {
            return world.proposals(dataSource);
        }

        @Bean
        JobHandlers.Registration overlayApplyRecorder() {
            return new JobHandlers.Registration(JobType.OVERLAY_APPLY, new JobHandler() {
                @Override
                public void handle(JobId job, String params, JobContext context) {
                    APPLIED.add(params);
                }

                @Override
                public boolean isDeterministic() {
                    return true;
                }
            });
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    Proposals proposals;

    @Autowired
    OverlayWorld world;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    JobQueue queue;

    Api api;
    int pr;
    PrSnapshot synced;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        pr = PRS.incrementAndGet();
        synced = snapshot(pr, "head", Instant.parse("2026-12-01T10:00:00Z"));
        snapshots.save(synced);
        world.head.set(Optional.of(world.overlay));
    }

    // ---------------------------------------------------------------- list

    @Test
    void listsByStatusAndPrOldestFirstWithTheValidationTheUserActsOn() {
        String ok = learn("where is an order stored?");
        String conflicting = learn(SAVED_QUESTION);

        JsonNode mine = ok(api.get(LIST, LIST + "?pr=" + pr));
        assertThat(ids(mine)).containsExactly(ok, conflicting);
        JsonNode first = mine.get(0);
        assertThat(first.get("kind").asString()).isEqualTo("LEARN");
        assertThat(first.get("module").asString()).isEqualTo("svc");
        assertThat(first.get("pr").asInt()).isEqualTo(pr);
        assertThat(first.get("status").asString()).isEqualTo("proposed");
        assertThat(first.get("replace").asBoolean()).isFalse();
        assertThat(first.has("job")).as("a proposal the user made has no job").isFalse();
        assertThat(first.get("payload").get("question").asString()).isEqualTo("where is an order stored?");
        assertThat(first.get("validation").get("ok").asBoolean()).isTrue();
        assertThat(first.get("validation").get("outcome").asString()).isEqualTo("OK");
        assertThat(first.get("validation").get("checkedAt").asString()).isEqualTo(world.overlay.hex());
        assertThat(first.get("validation").get("normalized").get("files").get(0).asString())
                .isEqualTo("/" + DAO_FILE);
        JsonNode second = mine.get(1).get("validation");
        assertThat(second.get("ok").asBoolean()).isFalse();
        assertThat(second.get("outcome").asString()).isEqualTo("FAILED");
        assertThat(second.get("conflicts").get(0).get("what").asString()).contains(SAVED_QUESTION);
        assertThat(second.get("conflicts").get(0).get("existing").asString()).contains("OrderService.java");
        assertThat(second.get("conflicts").get(0).get("replaced").asBoolean()).isFalse();

        assertThat(ids(ok(api.get(LIST, LIST + "?pr=" + pr + "&status=proposed"))))
                .containsExactly(ok, conflicting);
        assertThat(ok(api.get(LIST, LIST + "?pr=" + pr + "&status=approved"))).isEmpty();
        assertThat(ids(ok(api.get(LIST, LIST)))).contains(ok, conflicting);
        assertThat(ids(ok(api.get(LIST, LIST + "?status=proposed")))).contains(ok, conflicting);
        assertThat(api.get(LIST, LIST + "?status=done").status()).isEqualTo(400);
        assertThat(api.get(LIST, LIST + "?pr=0").status()).isEqualTo(400);
    }

    // ---------------------------------------------------------------- approve

    @Test
    void approvingAnOkProposalEnqueuesTheApplyJobOfItsPr() {
        String id = learn("where is an order stored?");

        JsonNode approved = ok(api.post(APPROVE, path(APPROVE, id), null));

        assertThat(approved.get("status").asString()).isEqualTo("approved");
        assertThat(approved.has("decidedAt")).isTrue();
        Job job = queue.findById(JobId.of(approved.get("applyJob").asString())).orElseThrow();
        assertThat(job.type()).isEqualTo(JobType.OVERLAY_APPLY);
        assertThat(job.prNumber()).isEqualTo(OptionalInt.of(pr));
        assertThat(job.headSha()).contains(synced.head().hex());
        assertThat(proposals.get(id).orElseThrow().status()).isEqualTo(ProposalStatus.APPROVED);
    }

    @Test
    void approveIsRefusedWhileTheValidationFailsAndNothingIsEnqueued() {
        String id = learn(SAVED_QUESTION);

        Api.Response refused = api.post(APPROVE, path(APPROVE, id), null);

        assertThat(refused.status()).isEqualTo(409);
        JsonNode problem = refused.json();
        assertThat(problem.get("code").asString()).isEqualTo(OverlayProblems.PROPOSAL_NOT_OK);
        assertThat(problem.get("errors").get(0).asString())
                .startsWith("duplicates the existing question")
                .contains(SAVED_QUESTION);
        assertThat(problem.get("proposal").get("status").asString()).isEqualTo("proposed");
        assertThat(proposals.get(id).orElseThrow().status()).isEqualTo(ProposalStatus.PROPOSED);
        assertThat(applyJobs()).isEmpty();
    }

    @Test
    void approveIsRefusedWhileAChecksCouldNotRun() {
        String id = learn("where is an order stored?");
        world.head.set(Optional.of(CommitSha.of("9".repeat(40))));

        Api.Response refused = api.post(APPROVE, path(APPROVE, id), null);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.json().get("code").asString()).isEqualTo(OverlayProblems.PROPOSAL_NOT_OK);
        assertThat(refused.json()
                        .get("proposal")
                        .get("validation")
                        .get("outcome")
                        .asString())
                .isEqualTo("INCOMPLETE");
        assertThat(refused.json().get("errors").get(0).asString()).contains("is not in Skeptic's clone");
        assertThat(proposals.get(id).orElseThrow().status()).isEqualTo(ProposalStatus.PROPOSED);
        assertThat(applyJobs()).isEmpty();
    }

    @Test
    void anApprovedProposalIsNotApprovedAgain() {
        String id = learn("where is an order stored?");
        ok(api.post(APPROVE, path(APPROVE, id), null));

        Api.Response again = api.post(APPROVE, path(APPROVE, id), null);

        assertThat(again.status()).isEqualTo(409);
        assertThat(again.json().get("code").asString()).isEqualTo(OverlayProblems.PROPOSAL_DECIDED);
        assertThat(again.json().get("proposal").get("status").asString()).isEqualTo("approved");
    }

    // ---------------------------------------------------------------- replace

    @Test
    void replacingTheConflictMakesItApprovable() {
        String id = learn(SAVED_QUESTION);

        JsonNode replaced = ok(api.post(REPLACE, path(REPLACE, id), null));

        assertThat(replaced.get("replace").asBoolean()).isTrue();
        assertThat(replaced.get("validation").get("ok").asBoolean()).isTrue();
        assertThat(replaced.get("validation")
                        .get("conflicts")
                        .get(0)
                        .get("replaced")
                        .asBoolean())
                .isTrue();
        assertThat(ok(api.post(APPROVE, path(APPROVE, id), null)).get("status").asString())
                .isEqualTo("approved");
    }

    @Test
    void replaceNeedsAConflict() {
        String id = learn("where is an order stored?");

        Api.Response refused = api.post(REPLACE, path(REPLACE, id), null);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.json().get("code").asString()).isEqualTo(OverlayProblems.REPLACE_REFUSED);
        assertThat(proposals.get(id).orElseThrow().replace()).isFalse();
    }

    // ---------------------------------------------------------------- reject

    @Test
    void rejectIsFinalAndTakesAnOptionalReason() {
        String id = learn("where is an order stored?");

        assertThat(api.post(REJECT, path(REJECT, id), "{\"reason\": \"" + "r".repeat(1001) + "\"}")
                        .status())
                .isEqualTo(400);
        assertThat(api.post(REJECT, path(REJECT, id), "{\"why\": \"x\"}").status())
                .isEqualTo(400);
        assertThat(proposals.get(id).orElseThrow().status()).isEqualTo(ProposalStatus.PROPOSED);

        JsonNode rejected = ok(api.post(REJECT, path(REJECT, id), "{\"reason\": \"not useful\"}"));
        assertThat(rejected.get("status").asString()).isEqualTo("rejected");

        Api.Response again = api.post(REJECT, path(REJECT, id), null);
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.json().get("code").asString()).isEqualTo(OverlayProblems.PROPOSAL_DECIDED);
        Api.Response approve = api.post(APPROVE, path(APPROVE, id), null);
        assertThat(approve.json().get("code").asString()).isEqualTo(OverlayProblems.PROPOSAL_DECIDED);
        assertThat(applyJobs()).isEmpty();
    }

    @Test
    void anApprovedProposalCanStillBeRejected() {
        String id = learn("where is an order stored?");
        ok(api.post(APPROVE, path(APPROVE, id), null));

        assertThat(ok(api.post(REJECT, path(REJECT, id), "{}")).get("status").asString())
                .isEqualTo("rejected");
    }

    // ---------------------------------------------------------------- edit

    @Test
    void editingValidatesAgainAndSendsAnApprovedProposalBack() {
        String conflicting = learn(SAVED_QUESTION);

        JsonNode edited = ok(api.patch(EDIT, path(EDIT, conflicting), "{\"question\": \"where is an order kept?\"}"));

        assertThat(edited.get("payload").get("question").asString()).isEqualTo("where is an order kept?");
        assertThat(edited.get("payload").get("files").get(0).asString())
                .as("the rest of the payload stays")
                .isEqualTo(DAO_FILE);
        assertThat(edited.get("validation").get("ok").asBoolean()).isTrue();
        ok(api.post(APPROVE, path(APPROVE, conflicting), null));

        JsonNode back = ok(api.patch(EDIT, path(EDIT, conflicting), "{\"question\": \"" + SAVED_QUESTION + "\"}"));
        assertThat(back.get("status").asString()).isEqualTo("proposed");
        assertThat(back.get("validation").get("ok").asBoolean()).isFalse();
        assertThat(api.post(APPROVE, path(APPROVE, conflicting), null).status()).isEqualTo(409);
    }

    @Test
    void anEditNamesOnlyFieldsTheKindHas() {
        String id = learn("where is an order stored?");

        assertThat(api.patch(EDIT, path(EDIT, id), "{\"note\": \"a flag's note\"}")
                        .status())
                .isEqualTo(400);
        assertThat(api.patch(EDIT, path(EDIT, id), "{\"files\": [\"x\"]}").status())
                .isEqualTo(400);
        assertThat(api.patch(EDIT, path(EDIT, id), "{}").status()).isEqualTo(400);
        assertThat(api.patch(EDIT, path(EDIT, id), "{\"question\": 3}").status())
                .isEqualTo(400);
        assertThat(api.patch(EDIT, path(EDIT, id), "{\"question\": \"" + "q".repeat(501) + "\"}")
                        .status())
                .isEqualTo(400);
        assertThat(proposals.get(id).orElseThrow().payloadJson()).contains("where is an order stored?");
    }

    @Test
    void anEditOfADecidedProposalIsRefused() {
        String id = learn("where is an order stored?");
        ok(api.post(REJECT, path(REJECT, id), null));

        Api.Response refused = api.patch(EDIT, path(EDIT, id), "{\"question\": \"anything?\"}");

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.json().get("code").asString()).isEqualTo(OverlayProblems.PROPOSAL_DECIDED);
    }

    // ---------------------------------------------------------------- unknown ids and the session token

    @Test
    void anUnknownIdIsA404Everywhere() {
        String id = "01JD0000000000000000000000";
        assertThat(api.post(APPROVE, path(APPROVE, id), null).status()).isEqualTo(404);
        assertThat(api.post(REJECT, path(REJECT, id), null).status()).isEqualTo(404);
        assertThat(api.post(REPLACE, path(REPLACE, id), null).status()).isEqualTo(404);
        assertThat(api.patch(EDIT, path(EDIT, id), "{\"question\": \"q?\"}").status())
                .isEqualTo(404);
    }

    @Test
    void everyWriteNeedsTheSessionToken() {
        String id = learn(SAVED_QUESTION);
        String other = learn("where is an order stored?");

        assertThat(api.withoutSession(HttpMethod.POST, path(APPROVE, other), null))
                .isEqualTo(403);
        assertThat(api.withoutSession(HttpMethod.POST, path(REJECT, other), "{}"))
                .isEqualTo(403);
        assertThat(api.withoutSession(HttpMethod.POST, path(REPLACE, id), null)).isEqualTo(403);
        assertThat(api.withoutSession(HttpMethod.PATCH, path(EDIT, other), "{\"question\": \"x?\"}"))
                .isEqualTo(403);
        assertThat(api.withoutSession(HttpMethod.POST, FLOW, flow().toString())).isEqualTo(403);

        assertThat(proposals.get(other).orElseThrow().status()).isEqualTo(ProposalStatus.PROPOSED);
        assertThat(proposals.get(other).orElseThrow().payloadJson()).doesNotContain("x?");
        assertThat(proposals.get(id).orElseThrow().replace()).isFalse();
        assertThat(proposals.forPr(PrNumber.of(pr))).hasSize(2);
        assertThat(applyJobs()).isEmpty();
    }

    // ---------------------------------------------------------------- the user's flows

    @Test
    void aDrawnFlowIsStoredValidatedWithNoJob() {
        int jobsBefore = queue.list(JobFilter.all()).size();

        Api.Response created = api.post(FLOW, FLOW, flow().toString());

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        JsonNode p = created.json();
        assertThat(p.get("kind").asString()).isEqualTo("FLOW");
        assertThat(p.get("module").asString()).isEqualTo("web");
        assertThat(p.get("status").asString()).isEqualTo("proposed");
        assertThat(p.get("pr").asInt()).isEqualTo(pr);
        assertThat(p.get("base").asString()).isEqualTo(synced.mergeBase().hex());
        assertThat(p.get("head").asString()).isEqualTo(synced.head().hex());
        assertThat(p.has("job")).isFalse();
        assertThat(p.get("payload").has("pr"))
                .as("pr, head and replace are not the flow")
                .isFalse();
        assertThat(p.get("payload").has("replace")).isFalse();
        JsonNode validation = p.get("validation");
        assertThat(validation.get("ok").asBoolean()).as(validation.toString()).isTrue();
        JsonNode normalized = validation.get("normalized");
        assertThat(normalized.get("id").asString()).startsWith("FL-");
        assertThat(normalized.get("entry").get("display").asString()).isEqualTo("POST /orders");
        assertThat(normalized.get("by").get("kind").asString()).isEqualTo("user");
        assertThat(queue.list(JobFilter.all())).hasSize(jobsBefore);
    }

    @Test
    void aFlowWhoseQuestionExistsIsRefusedWithoutReplaceAndLeavesNothingWaiting() {
        ObjectNode body = flow().put("question", POSTED_QUESTION);

        Api.Response refused = api.post(FLOW, FLOW, body.toString());

        assertThat(refused.status()).isEqualTo(409);
        JsonNode problem = refused.json();
        assertThat(problem.get("code").asString()).isEqualTo(OverlayProblems.FLOW_EXISTS);
        assertThat(problem.get("conflicts").get(0).get("what").asString()).contains(POSTED_QUESTION);
        assertThat(problem.get("conflicts").get(0).get("existing").asString()).contains("Api.java");
        assertThat(proposals.forPr(PrNumber.of(pr)))
                .allSatisfy(p -> assertThat(p.status()).isEqualTo(ProposalStatus.REJECTED));

        Api.Response replaced = api.post(FLOW, FLOW, body.put("replace", true).toString());
        assertThat(replaced.status()).as(replaced.body()).isEqualTo(201);
        assertThat(replaced.json().get("replace").asBoolean()).isTrue();
        assertThat(replaced.json().get("validation").get("ok").asBoolean()).isTrue();
        assertThat(replaced.json().get("status").asString()).isEqualTo("proposed");
    }

    @Test
    void aFlowThatBreaksARuleIsRefusedAndNotStored() {
        ObjectNode body = flow();
        ((ObjectNode) body.get("steps").get(1)).put("id", "svc.Nowhere#gone()");

        Api.Response refused = api.post(FLOW, FLOW, body.toString());

        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.json().get("code").asString()).isEqualTo(OverlayProblems.PROPOSAL_INVALID);
        assertThat(refused.json().get("errors").get(0).asString()).contains("svc.Nowhere#gone()");
        assertThat(proposals.forPr(PrNumber.of(pr))).isEmpty();
    }

    @Test
    void theFormBeforeVersionOneIsRefusedWithWhatToSend() {
        ObjectNode old = JSON.createObjectNode()
                .put("module", "web")
                .put("title", "Post")
                .put("commit", "a".repeat(40));
        ArrayNode steps = old.putArray("steps");
        steps.addObject().put("symbol", POST).put("note", "n").put("computed", true);
        steps.addObject()
                .put("symbol", SAVE)
                .put("path", "svc/OrderService.java")
                .put("note", "m");

        Api.Response refused = api.post(FLOW, FLOW, old.put("pr", pr).toString());

        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.json().get("code").asString()).isEqualTo(OverlayProblems.PROPOSAL_INVALID);
        assertThat(texts(refused.json().get("errors")))
                .contains(
                        "title is the form before version 1: send name",
                        "step 1: symbol is the form before version 1: send id and edge",
                        "step 2: path is the form before version 1: send file");
        assertThat(proposals.forPr(PrNumber.of(pr))).isEmpty();
    }

    @Test
    void aFlowNeedsASyncedPr() {
        assertThat(api.post(FLOW, FLOW, flow().put("pr", 999_999).toString())
                        .json()
                        .get("code")
                        .asString())
                .isEqualTo(OverlayProblems.PR_NOT_SYNCED);
        assertThat(api.post(FLOW, FLOW, flow().put("head", "b".repeat(40)).toString())
                        .status())
                .isEqualTo(404);
        ObjectNode withoutPr = flow();
        withoutPr.remove("pr");
        Api.Response noPr = api.post(FLOW, FLOW, withoutPr.toString());
        assertThat(noPr.status()).isEqualTo(400);
        assertThat(api.post(FLOW, FLOW, flow().put("head", synced.head().hex()).toString())
                        .status())
                .isEqualTo(201);
    }

    // ---------------------------------------------------------------- helpers

    private ObjectNode flow() {
        ObjectNode body =
                JSON.createObjectNode().put("pr", pr).put("module", "web").put("name", "Post an order");
        body.putObject("entry").put("id", POST).put("kind", "REST");
        ArrayNode steps = body.putArray("steps");
        steps.addObject().put("id", SAVE).put("edge", "call").put("note", "saves it");
        steps.addObject().put("id", DAO_SAVE).put("edge", "call");
        return body;
    }

    /** A learn proposal the user made in the PR, stored by the store as the MCP tool's would be. */
    private String learn(String question) {
        ObjectNode payload = JSON.createObjectNode().put("module", "svc").put("question", question);
        payload.putArray("files").add(DAO_FILE);
        ProposalResult result = proposals.submit(
                new ProposalContext(Optional.empty(), synced.pr(), synced.mergeBase(), synced.head()),
                new OverlayProposal(Optional.empty(), ProposalKind.LEARN, "svc", payload.toString()));
        assertThat(result).isInstanceOf(ProposalResult.Queued.class);
        return ((ProposalResult.Queued) result).id();
    }

    private List<Job> applyJobs() {
        return queue.list(new JobFilter(OptionalInt.of(pr), Optional.empty())).stream()
                .filter(j -> j.type() == JobType.OVERLAY_APPLY)
                .toList();
    }

    private static String path(String template, String id) {
        return template.replace("{id}", id);
    }

    private static JsonNode ok(Api.Response response) {
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json();
    }

    private static List<String> ids(JsonNode list) {
        return list.valueStream().map(p -> p.get("id").asString()).toList();
    }

    private static List<String> texts(JsonNode list) {
        return list.valueStream()
                .map(n -> n.isString() ? n.asString() : n.toString())
                .toList();
    }
}
