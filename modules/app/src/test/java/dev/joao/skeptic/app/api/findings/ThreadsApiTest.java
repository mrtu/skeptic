package dev.joao.skeptic.app.api.findings;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.app.security.SessionTokenFilter;
import dev.joao.skeptic.core.finding.AskResult;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.finding.ProposalSubmission;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.thread.Author;
import dev.joao.skeptic.findings.thread.Threads;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.StreamSupport;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * The thread, proposal, history and rollback endpoints (THR-5, finding-threads §6) over the real findings module and
 * queue, with the reply held by {@link AskStubs.HeldAsk} (no {@code claude}) and the skill's linter faked. Each test
 * seeds its own PR from {@code fixtures/findings/NO-ISSUE_pr_301_review.md}. Every response is checked against the
 * contract.
 */
@SpringBootTest(properties = dev.joao.skeptic.app.api.jobs.GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, AskStubs.class})
class ThreadsApiTest {

    private static final Instant SYNCED = Instant.parse("2026-12-01T10:00:00Z");
    private static final Path REVIEWS = tempDir();
    private static final Path FIXTURE = Path.of("../../fixtures/findings/NO-ISSUE_pr_301_review.md");
    private static final String WHY = "The filter checks the org on every path that reaches save.";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("skeptic.review.reviews-dir", REVIEWS::toString);
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    UlidGenerator ids;

    @Autowired
    DataSource dataSource;

    @Autowired
    JobQueue queue;

    @Autowired
    AskSink sink;

    @Autowired
    Threads threads;

    @Autowired
    AskStubs.HeldAsk held;

    @Autowired
    AskStubs.SettableGate gate;

    @Autowired
    AskStubs.SettableReopen reopen;

    private Api api() {
        return new Api(mvc);
    }

    @BeforeEach
    void hold() {
        held.hold();
    }

    /**
     * {@code NoUnattributedEvents} reads the files {@code TestDatabase} makes, and the app's context runs on a database
     * in memory: the same check, on it, after each test. Every change these endpoints made names its actor.
     */
    @AfterEach
    void everyChangeIsAttributed() {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM finding_change WHERE scope_id IS NULL AND length(finding_key) = 26")
                        .query(Long.class)
                        .single())
                .as("changes no recorded operation claimed")
                .isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM finding_event WHERE actor_kind = 'UNATTRIBUTED'")
                        .query(Long.class)
                        .single())
                .as("UNATTRIBUTED events")
                .isZero();
    }

    @AfterEach
    void release() {
        gate.refusal.set(Optional.empty());
        reopen.accepts = true;
        held.releaseAll();
    }

    // ------------------------------------------------------------------ thread

    @Test
    void aNoteIsPostedWithoutAJobAndTheThreadServesItAsStored() {
        seed(8101);
        String key = key(8101, "8101-W1");
        String hostile = "<img src=x onerror=alert(1)> ‮evil‬ cc @org/team\nsecond line";

        Api.Response posted = postMessage(key, "{\"text\":" + json(hostile) + ",\"ask\":false}");

        assertThat(posted.status()).as(posted.body()).isEqualTo(202);
        assertThat(posted.json().has("job")).isFalse();
        JsonNode message = posted.json().get("message");
        assertThat(message.get("author").asString()).isEqualTo("USER");
        assertThat(message.get("text").asString()).isEqualTo(hostile);
        assertThat(message.get("head").asString()).isEqualTo(sha("head").hex());

        JsonNode thread = thread(key);
        assertThat(thread.get("messages")).hasSize(1);
        assertThat(thread.get("messages").get(0).get("text").asString()).isEqualTo(hostile);
        assertThat(thread.get("readOnly").asBoolean()).isFalse();
        assertThat(thread.has("running")).isFalse();
        assertThat(thread.get("remainingUsd").decimalValue()).isEqualByComparingTo("5.00");
        assertThat(finding(8101, "8101-W1").get("threadSize").asInt()).isEqualTo(1);
        assertThat(queue.list(JobFilter.forPr(8101))).isEmpty();
        // The user's post is attributed to the user
        JsonNode event = api().get("/api/findings/{key}/events", "/api/findings/" + key + "/events")
                .json()
                .get(0);
        assertThat(event.get("operation").asString()).isEqualTo("MESSAGE_POSTED");
        assertThat(event.get("actor").get("kind").asString()).isEqualTo("USER");
        assertThat(event.get("refs").get("message").asString())
                .isEqualTo(message.get("id").asString());
    }

    @Test
    void sendPostsTheMessageAndEnqueuesTheReplyPinnedToTheLatestSyncedHead() {
        seed(8102);
        String key = key(8102, "8102-W1");

        Api.Response posted = postMessage(key, "{\"text\":\"Is the org checked?\",\"context\":\"a log\",\"ask\":true}");

        assertThat(posted.status()).as(posted.body()).isEqualTo(202);
        JsonNode job = posted.json().get("job");
        assertThat(job.get("type").asString()).isEqualTo("ASK");
        assertThat(job.get("pr").asInt()).isEqualTo(8102);
        assertThat(job.get("head").asString()).isEqualTo(sha("head").hex());
        String message = posted.json().get("message").get("id").asString();
        assertThat(posted.json().get("message").get("context").asString()).isEqualTo("a log");
        var row = queue.findById(JobId.of(job.get("id").asString())).orElseThrow();
        assertThat(row.params())
                .isEqualTo("{\"target\":\"FINDING\",\"finding\":\"" + key + "\",\"message\":\"" + message + "\"}");

        JsonNode thread = thread(key);
        assertThat(thread.get("running").get("id").asString())
                .isEqualTo(job.get("id").asString());
    }

    @Test
    void aReplyIsRefusedBeforeAnythingIsPosted() {
        seed(8103);
        String w1 = key(8103, "8103-W1");
        String w2 = key(8103, "8103-W2");
        String s1 = key(8103, "8103-S1");

        gate.refusal.set(Optional.of("no pre-flight result for this CLI"));
        refused(w1, "PREFLIGHT_NOT_PASSED");
        gate.refusal.set(Optional.empty());

        assertThat(postMessage(w1, "{\"text\":\"first\",\"ask\":true}").status())
                .isEqualTo(202);
        refused(w1, "ASK_RUNNING");
        assertThat(postMessage(w2, "{\"text\":\"second\",\"ask\":true}").status())
                .isEqualTo(202);
        assertThat(postMessage(s1, "{\"text\":\"third\",\"ask\":true}").status())
                .isEqualTo(202);
        String w3 = addFinding(8103);
        refused(w3, "ASK_QUEUE_FULL");
        // A note still goes in: only a reply costs money
        assertThat(postMessage(w3, "{\"text\":\"a note\",\"ask\":false}").status())
                .isEqualTo(202);

        held.releaseAll();
        await(
                "the replies to end",
                () -> queue.list(JobFilter.forPr(8103)).stream()
                        .allMatch(j -> j.status().isTerminal()));
        spend(8103, "5.00");
        refused(w1, "BUDGET_EXHAUSTED");
        assertThat(thread(w1).get("remainingUsd").decimalValue()).isEqualByComparingTo("0");
    }

    @Test
    void aFullThreadIsReadOnlyAndRefusesTheUsersMessage() {
        seed(8104);
        String key = key(8104, "8104-W1");
        FindingKey finding = FindingKey.of(key);
        for (int i = 0; i < Threads.MAX_MESSAGES - 2; i++) {
            threads.post(
                    finding,
                    Author.user("user"),
                    "message " + i,
                    Optional.empty(),
                    Optional.empty(),
                    Optional.of(sha("head")),
                    Optional.empty());
        }
        threads.post(
                finding,
                Author.system(),
                "Skeptic's note.",
                Optional.empty(),
                Optional.empty(),
                Optional.of(sha("head")),
                Optional.empty());
        assertThat(thread(key).get("readOnly").asBoolean()).isTrue();

        for (String ask : List.of("true", "false")) {
            Api.Response response = postMessage(key, "{\"text\":\"one more\",\"ask\":" + ask + "}");
            assertThat(response.status()).as(response.body()).isEqualTo(409);
            assertThat(response.json().get("code").asString()).isEqualTo("THREAD_FULL");
        }
        assertThat(threads.size(finding)).isEqualTo(Threads.MAX_MESSAGES - 1);
        assertThat(queue.list(JobFilter.forPr(8104))).isEmpty();
    }

    @Test
    void aMessageOverTheLimitsIsA400AndAnUnknownFindingA404() {
        seed(8105);
        String key = key(8105, "8105-W1");
        for (String body : List.of(
                "{\"text\":\"\",\"ask\":false}",
                "{\"text\":\"  \\n \",\"ask\":true}",
                "{\"text\":" + json("a".repeat(Threads.MAX_TEXT + 1)) + ",\"ask\":true}",
                "{\"text\":\"ok\",\"context\":" + json("c".repeat(Threads.MAX_CONTEXT + 1)) + ",\"ask\":true}",
                "{\"text\":\"ok\"}",
                "{\"text\":\"ok\",\"ask\":true,\"finding\":\"x\"}")) {
            Api.Response response = postMessage(key, body);
            assertThat(response.status()).as(body).isEqualTo(400);
        }
        assertThat(postMessage(key, "{\"text\":" + json("😀".repeat(Threads.MAX_TEXT)) + ",\"ask\":false}")
                        .status())
                .isEqualTo(202);
        assertThat(threads.size(FindingKey.of(key))).isEqualTo(1);
        assertThat(queue.list(JobFilter.forPr(8105))).isEmpty();

        String unknown = ids.next();
        assertThat(api().get("/api/findings/{key}/thread", "/api/findings/" + unknown + "/thread")
                        .status())
                .isEqualTo(404);
        assertThat(postMessage(unknown, "{\"text\":\"hi\",\"ask\":true}").status())
                .isEqualTo(404);
    }

    @Test
    void anAskPostedToTheJobsApiMeetsTheSameLimits() {
        seed(8106);
        String key = key(8106, "8106-W1");
        String message = postMessage(key, "{\"text\":\"note\",\"ask\":false}")
                .json()
                .get("message")
                .get("id")
                .asString();
        String body = "{\"type\":\"ASK\",\"pr\":8106,\"params\":{\"target\":\"FINDING\",\"finding\":\"" + key
                + "\",\"message\":\"" + message + "\"}}";

        gate.refusal.set(Optional.of("closed"));
        Api.Response closed = api().post("/api/jobs", "/api/jobs", body);
        assertThat(closed.status()).isEqualTo(409);
        assertThat(closed.json().get("code").asString()).isEqualTo("PREFLIGHT_NOT_PASSED");
        gate.refusal.set(Optional.empty());

        Api.Response created = api().post("/api/jobs", "/api/jobs", body);
        assertThat(created.status()).as(created.body()).isEqualTo(202);
        assertThat(created.json().get("head").asString()).isEqualTo(sha("head").hex());
        Api.Response again = api().post("/api/jobs", "/api/jobs", body.replace(message, ids.next()));
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.json().get("code").asString()).isEqualTo("ASK_RUNNING");
        Api.Response other = api().post("/api/jobs", "/api/jobs", body.replace("FINDING\"", "LINE\""));
        assertThat(other.status()).isEqualTo(400);
        assertThat(other.json().get("code").asString()).isEqualTo("INVALID_PARAMS");
    }

    @Test
    void anAskPostedToTheJobsApiIsPinnedToTheLatestHeadWhateverHeadItNames() {
        seed(8111);
        String key = key(8111, "8111-W1");
        String message = postMessage(key, "{\"text\":\"note\",\"ask\":false}")
                .json()
                .get("message")
                .get("id")
                .asString();
        // Another head, whose cap the budget check never read
        String body = "{\"type\":\"ASK\",\"pr\":8111,\"head\":\"" + sha("base").hex()
                + "\",\"params\":{\"target\":\"FINDING\",\"finding\":\"" + key + "\",\"message\":\"" + message + "\"}}";

        Api.Response created = api().post("/api/jobs", "/api/jobs", body);

        assertThat(created.status()).as(created.body()).isEqualTo(202);
        assertThat(created.json().get("head").asString()).isEqualTo(sha("head").hex());
        assertThat(queue.findById(JobId.of(created.json().get("id").asString()))
                        .orElseThrow()
                        .headSha())
                .contains(sha("head").hex());
    }

    // ------------------------------------------------------------------ proposals

    @Test
    void aStaleConfirmationIsBoundToTheDifferencesShown() {
        seed(8112);
        String key = key(8112, "8112-W1");
        String severity = propose(8112, key, new ProposalSubmission.SeverityChange(Severity.NIT, WHY));
        assertThat(api().patch("/api/findings/{key}", "/api/findings/" + key, "{\"severity\":\"BLOCKER\"}")
                        .status())
                .isEqualTo(200);
        JsonNode shown = finding(8112, "8112-W1").get("proposals").get(0).get("staleChanges");
        List<String> changes = new ArrayList<>();
        shown.forEach(c -> changes.add(c.asString()));
        String digest = PendingEdits.staleDigest(changes);

        // The 409 carries the digest of the differences now, which are the ones shown
        Api.Response refused =
                api().post("/api/edits/{id}/accept", "/api/edits/" + severity + "/accept", "{\"confirmStale\":false}");
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.json().get("code").asString()).isEqualTo("PROPOSAL_STALE");
        assertThat(refused.json().get(ProposalsController.STALE_DIGEST).asString())
                .isEqualTo(digest);

        // A digest of other differences is refused again, with the current one
        String other = PendingEdits.staleDigest(List.of("its severity was warning, it is nit"));
        Api.Response moved = api().post(
                        "/api/edits/{id}/accept",
                        "/api/edits/" + severity + "/accept",
                        "{\"confirmStale\":true,\"staleDigest\":\"" + other + "\"}");
        assertThat(moved.status()).as(moved.body()).isEqualTo(409);
        assertThat(moved.json().get("code").asString()).isEqualTo("PROPOSAL_STALE");
        assertThat(moved.json().get(ProposalsController.STALE_DIGEST).asString())
                .isEqualTo(digest);
        assertThat(finding(8112, "8112-W1").get("proposals")).hasSize(1);

        // A malformed digest is a 400
        assertThat(api().post(
                                "/api/edits/{id}/accept",
                                "/api/edits/" + severity + "/accept",
                                "{\"confirmStale\":true,\"staleDigest\":\"ABC\"}")
                        .status())
                .isEqualTo(400);

        Api.Response confirmed = api().post(
                        "/api/edits/{id}/accept",
                        "/api/edits/" + severity + "/accept",
                        "{\"confirmStale\":true,\"staleDigest\":\"" + digest + "\"}");
        assertThat(confirmed.status()).as(confirmed.body()).isEqualTo(200);
        assertThat(confirmed.json().get("payload").get("severity").asString()).isEqualTo("NIT");
    }

    @Test
    void acceptMakesTheProposalTheUsersPendingEditAndADecidedOneIsRefused() {
        seed(8107);
        String key = key(8107, "8107-W1");
        String edit = propose(8107, key, new ProposalSubmission.SeverityChange(Severity.NIT, WHY));

        JsonNode listed = finding(8107, "8107-W1");
        assertThat(listed.get("pendingEdits")).isEmpty();
        JsonNode proposal = listed.get("proposals").get(0);
        assertThat(proposal.get("id").asString()).isEqualTo(edit);
        assertThat(proposal.get("state").asString()).isEqualTo("PROPOSED");
        assertThat(proposal.get("origin").asString()).isEqualTo("AGENT_PROPOSAL");
        assertThat(proposal.get("rationale").asString()).isEqualTo(WHY);
        assertThat(proposal.get("stale").asBoolean()).isFalse();
        assertThat(thread(key).get("proposals").get(0).get("id").asString()).isEqualTo(edit);

        Api.Response accepted = api().post("/api/edits/{id}/accept", "/api/edits/" + edit + "/accept", null);

        assertThat(accepted.status()).as(accepted.body()).isEqualTo(200);
        assertThat(accepted.json().get("state").asString()).isEqualTo("PENDING");
        assertThat(accepted.json().get("by").asString()).isEqualTo(EditsController.BY);
        assertThat(accepted.json().get("payload").get("severity").asString()).isEqualTo("NIT");
        JsonNode after = finding(8107, "8107-W1");
        assertThat(after.get("proposals")).isEmpty();
        assertThat(after.get("pendingEdits").get(0).get("origin").asString()).isEqualTo("AGENT_PROPOSAL");

        for (String action : List.of("accept", "reject")) {
            Api.Response decided = api().post("/api/edits/{id}/" + action, "/api/edits/" + edit + "/" + action, "{}");
            assertThat(decided.status()).as(action).isEqualTo(409);
            assertThat(decided.json().get("code").asString()).isEqualTo(ProposalsController.PROPOSAL_DECIDED);
        }
        String unknown = ids.next();
        assertThat(api().post("/api/edits/{id}/accept", "/api/edits/" + unknown + "/accept", null)
                        .status())
                .isEqualTo(404);
        assertThat(api().post("/api/edits/{id}/reject", "/api/edits/" + unknown + "/reject", null)
                        .status())
                .isEqualTo(404);
        // The user's own pending edit is no proposal either
        String own = after.get("pendingEdits").get(0).get("id").asString();
        assertThat(api().post("/api/edits/{id}/reject", "/api/edits/" + own + "/reject", null)
                        .json()
                        .get("code")
                        .asString())
                .isEqualTo(ProposalsController.PROPOSAL_DECIDED);
    }

    @Test
    void rejectKeepsTheReasonAndAStaleProposalNeedsAConfirmation() {
        seed(8108);
        String key = key(8108, "8108-W1");
        String rejected = propose(8108, key, new ProposalSubmission.VoidFinding("Guarded by OrgFilter", WHY));

        Api.Response reject = api().post(
                        "/api/edits/{id}/reject",
                        "/api/edits/" + rejected + "/reject",
                        "{\"reason\":\"<b>No</b>, the filter is off for admins\"}");

        assertThat(reject.status()).as(reject.body()).isEqualTo(200);
        assertThat(reject.json().get("state").asString()).isEqualTo("REJECTED");
        assertThat(reject.json().get("rejectReason").asString()).isEqualTo("<b>No</b>, the filter is off for admins");
        assertThat(reject.json().get("origin").asString()).isEqualTo("AGENT_PROPOSAL");
        assertThat(api().post("/api/edits/{id}/reject", "/api/edits/" + rejected + "/reject", "{\"why\":1}")
                        .status())
                .isEqualTo(400);

        String severity = propose(8108, key, new ProposalSubmission.SeverityChange(Severity.NIT, WHY));
        // The user's own severity edit comes after it: the proposal is stale
        assertThat(api().patch("/api/findings/{key}", "/api/findings/" + key, "{\"severity\":\"BLOCKER\"}")
                        .status())
                .isEqualTo(200);
        JsonNode stale = finding(8108, "8108-W1").get("proposals").get(0);
        assertThat(stale.get("stale").asBoolean()).isTrue();
        assertThat(stale.get("staleChanges")).isNotEmpty();

        Api.Response refused =
                api().post("/api/edits/{id}/accept", "/api/edits/" + severity + "/accept", "{\"confirmStale\":false}");
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.json().get("code").asString()).isEqualTo("PROPOSAL_STALE");
        assertThat(refused.json().get("errors")).isNotEmpty();

        Api.Response confirmed =
                api().post("/api/edits/{id}/accept", "/api/edits/" + severity + "/accept", "{\"confirmStale\":true}");
        assertThat(confirmed.status()).as(confirmed.body()).isEqualTo(200);
        // It replaced the user's own severity edit
        JsonNode after = finding(8108, "8108-W1");
        assertThat(after.get("pendingEdits")).hasSize(1);
        assertThat(after.get("pendingEdits")
                        .get(0)
                        .get("payload")
                        .get("severity")
                        .asString())
                .isEqualTo("NIT");
    }

    @Test
    void aReopenTheLinterCannotTakeUnderItsIdNeedsANewId() {
        Path file = seed(8109);
        String key = key(8109, "8109-W1");
        assertThat(api().patch("/api/findings/{key}", "/api/findings/" + key, "{\"void\":{\"reason\":\"Not real\"}}")
                        .status())
                .isEqualTo(200);
        assertThat(exportAndWait(8109)).isEqualTo("SUCCEEDED");
        String edit = propose(8109, key, new ProposalSubmission.Reopen("The invalidation path is never called."));
        assertThat(finding(8109, "8109-W1").get("proposals").get(0).get("kind").asString())
                .isEqualTo("reopen");

        reopen.accepts = false;
        assertThat(finding(8109, "8109-W1")
                        .get("proposals")
                        .get(0)
                        .get("payload")
                        .get("reopenAs")
                        .asString())
                .isEqualTo("NEW_ID");
        Api.Response refused = api().post("/api/edits/{id}/accept", "/api/edits/" + edit + "/accept", null);
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.json().get("code").asString()).isEqualTo("REOPEN_NEEDS_NEW_ID");

        reopen.accepts = true;
        Api.Response accepted = api().post("/api/edits/{id}/accept", "/api/edits/" + edit + "/accept", null);
        assertThat(accepted.status()).as(accepted.body()).isEqualTo(200);
        assertThat(accepted.json().get("kind").asString()).isEqualTo("reopen");
        assertThat(accepted.json().get("payload").get("reopenAs").asString()).isEqualTo("SAME_ID");

        // The linter changes its mind before the export: the export names the way out and writes nothing
        reopen.accepts = false;
        String before = read(file);
        Api.Response export = api().post("/api/prs/{n}/export", "/api/prs/8109/export", null);
        assertThat(export.status()).isEqualTo(409);
        assertThat(export.json().get("code").asString()).isEqualTo("REOPEN_NEEDS_NEW_ID");
        assertThat(export.json().get("errors").get(0).asString())
                .contains("8109-W1")
                .contains(accepted.json().get("id").asString())
                .contains("Reopens 8109-W1");
        assertThat(read(file)).isEqualTo(before);
    }

    // ------------------------------------------------------------------ history

    @Test
    void eventsArePagedByIdAndAnUnknownFindingIsA404() {
        seed(8110);
        String key = key(8110, "8110-W1");
        for (int i = 0; i < 3; i++) {
            postMessage(key, "{\"text\":\"note " + i + "\",\"ask\":false}");
        }
        JsonNode all = api().get("/api/findings/{key}/events", "/api/findings/" + key + "/events")
                .json();
        assertThat(all).hasSizeGreaterThanOrEqualTo(4);
        JsonNode first = api().get("/api/findings/{key}/events", "/api/findings/" + key + "/events?limit=2")
                .json();
        assertThat(first).hasSize(2);
        JsonNode second = api().get(
                        "/api/findings/{key}/events",
                        "/api/findings/" + key + "/events?limit=2&before="
                                + first.get(1).get("id").asString())
                .json();
        assertThat(second.get(0).get("id").asString())
                .isEqualTo(all.get(2).get("id").asString());
        assertThat(all.get(all.size() - 1).get("operation").asString()).isEqualTo("CREATED");
        assertThat(api().get("/api/findings/{key}/events", "/api/findings/" + key + "/events?limit=0")
                        .status())
                .isEqualTo(400);
        assertThat(api().get("/api/findings/{key}/events", "/api/findings/" + key + "/events?before=x")
                        .status())
                .isEqualTo(400);
        assertThat(api().get("/api/findings/{key}/events", "/api/findings/" + ids.next() + "/events")
                        .status())
                .isEqualTo(404);
    }

    @Test
    void activityMergesEventsAndRunsAndItsPagingIsStableWhileEventsArrive() {
        seed(8111);
        String w1 = key(8111, "8111-W1");
        String w2 = key(8111, "8111-W2");
        for (int i = 0; i < 3; i++) {
            postMessage(i % 2 == 0 ? w1 : w2, "{\"text\":\"note " + i + "\",\"ask\":false}");
        }
        List<String> everything = activityIds(8111, 500, "");
        assertThat(everything).anyMatch(id -> id.startsWith("R:")).anyMatch(id -> id.startsWith("E:"));

        List<String> paged = new ArrayList<>();
        Optional<String> next = Optional.empty();
        int pages = 0;
        do {
            JsonNode page = api().get(
                            "/api/prs/{n}/activity",
                            "/api/prs/8111/activity?limit=2"
                                    + next.map(n -> "&before=" + n).orElse(""))
                    .json();
            page.get("items").forEach(item -> paged.add(itemId(item)));
            next = page.has("next") ? Optional.of(page.get("next").asString()) : Optional.empty();
            // New events arrive between pages: they are newer than any cursor, so no page repeats or skips one
            postMessage(w2, "{\"text\":\"while paging " + pages + "\",\"ask\":false}");
            pages++;
        } while (next.isPresent());

        assertThat(paged).containsExactlyElementsOf(everything);
        assertThat(new HashSet<>(paged)).hasSize(paged.size());

        // Filtered: events only, of the kinds named
        JsonNode users = api().get(
                        "/api/prs/{n}/activity", "/api/prs/8111/activity?actor=USER&operation=MESSAGE_POSTED")
                .json();
        assertThat(users.get("items")).isNotEmpty().allSatisfy(item -> {
            assertThat(item.get("type").asString()).isEqualTo("EVENT");
            assertThat(item.get("event").get("actor").get("kind").asString()).isEqualTo("USER");
        });
        assertThat(api().get("/api/prs/{n}/activity", "/api/prs/8111/activity?actor=NOBODY")
                        .status())
                .isEqualTo(400);
        assertThat(api().get("/api/prs/{n}/activity", "/api/prs/8111/activity?before=garbage")
                        .status())
                .isEqualTo(400);
        assertThat(api().get("/api/prs/{n}/activity", "/api/prs/8199/activity").status())
                .isEqualTo(404);
    }

    @Test
    void rollbackPreviewsThenAppliesInverseEditsAndRefusesAPlanThatMoved() throws IOException {
        Path file = seed(8112);
        String key = key(8112, "8112-W2");
        JsonNode events = api().get("/api/findings/{key}/events", "/api/findings/" + key + "/events")
                .json();
        String created = events.get(events.size() - 1).get("id").asString();
        assertThat(api().patch("/api/findings/{key}", "/api/findings/" + key, "{\"severity\":\"BLOCKER\"}")
                        .status())
                .isEqualTo(200);
        assertThat(exportAndWait(8112)).isEqualTo("SUCCEEDED");
        assertThat(read(file)).contains("Blocker");

        Api.Response preview = rollback(key, "{\"to\":\"" + created + "\",\"preview\":true}");
        assertThat(preview.status()).as(preview.body()).isEqualTo(200);
        JsonNode plan = preview.json();
        assertThat(plan.get("edits").get(0).get("action").asString()).isEqualTo("CREATE");
        assertThat(plan.get("edits").get(0).get("kind").asString()).isEqualTo("severity");
        assertThat(plan.get("edits").get(0).get("payload").get("severity").asString())
                .isEqualTo("WARNING");
        // A preview changes nothing
        assertThat(finding(8112, "8112-W2").get("pendingEdits")).isEmpty();

        // The finding changes between the preview and the apply
        assertThat(api().patch("/api/findings/{key}", "/api/findings/" + key, "{\"text\":{\"what\":\"Grows.\"}}")
                        .status())
                .isEqualTo(200);
        Api.Response moved = rollback(
                key,
                "{\"to\":\"" + created + "\",\"planSha256\":\""
                        + plan.get("planSha256").asString() + "\"}");
        assertThat(moved.status()).isEqualTo(409);
        assertThat(moved.json().get("code").asString()).isEqualTo("ROLLBACK_PLAN_CHANGED");
        JsonNode newPlan = moved.json().get("plan");
        assertThat(newPlan.get("planSha256").asString())
                .isNotEqualTo(plan.get("planSha256").asString());

        Api.Response applied = rollback(
                key,
                "{\"to\":\"" + created + "\",\"planSha256\":\""
                        + newPlan.get("planSha256").asString() + "\"}");
        assertThat(applied.status()).as(applied.body()).isEqualTo(201);
        assertThat(applied.json().get("edits"))
                .isNotEmpty()
                .allSatisfy(e -> assertThat(e.get("origin").asString()).isEqualTo("ROLLBACK"));
        JsonNode latest = api().get("/api/findings/{key}/events", "/api/findings/" + key + "/events?limit=1")
                .json()
                .get(0);
        assertThat(latest.get("operation").asString()).isEqualTo("ROLLBACK_REQUESTED");
        assertThat(latest.get("id").asString())
                .isEqualTo(applied.json().get("event").asString());
        assertThat(latest.get("refs").get("rollbackOf").asString()).isEqualTo(created);
        assertThat(latest.get("actor").get("kind").asString()).isEqualTo("USER");

        assertThat(exportAndWait(8112)).isEqualTo("SUCCEEDED");
        assertThat(read(file)).contains("##### 8112-W2 - Cache is unbounded").contains("changed from Blocker");

        assertThat(rollback(key, "{\"to\":\"" + created + "\"}").status()).isEqualTo(400);
        assertThat(rollback(key, "{\"to\":\"" + ids.next() + "\",\"preview\":true}")
                        .status())
                .isEqualTo(400);
        assertThat(rollback(ids.next(), "{\"to\":\"" + created + "\",\"preview\":true}")
                        .status())
                .isEqualTo(404);
    }

    // ------------------------------------------------------------------ security

    @Test
    void everyMutationNeedsTheSessionTokenAndALocalOriginAndNoReadChangesState() {
        seed(8113);
        String key = key(8113, "8113-W1");
        String edit = propose(8113, key, new ProposalSubmission.SeverityChange(Severity.NIT, WHY));
        String event = api().get("/api/findings/{key}/events", "/api/findings/" + key + "/events")
                .json()
                .get(0)
                .get("id")
                .asString();
        Map<String, String> writes = Map.of(
                "/api/findings/" + key + "/thread/messages", "{\"text\":\"hi\",\"ask\":true}",
                "/api/edits/" + edit + "/accept", "{}",
                "/api/edits/" + edit + "/reject", "{}",
                "/api/findings/" + key + "/rollback",
                        "{\"to\":\"" + event + "\",\"planSha256\":\"" + "0".repeat(64) + "\"}");
        long before = changes();
        for (var write : writes.entrySet()) {
            assertThat(api().withoutSession(HttpMethod.POST, write.getKey(), write.getValue()))
                    .as("no token %s", write.getKey())
                    .isEqualTo(403);
            int foreign = mvc.post()
                    .uri(write.getKey())
                    .header("Host", "127.0.0.1:7779")
                    .header("Origin", "https://evil.example")
                    .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(write.getValue())
                    .exchange()
                    .getResponse()
                    .getStatus();
            assertThat(foreign).as("foreign origin %s", write.getKey()).isEqualTo(403);
        }
        assertThat(changes()).isEqualTo(before);
        assertThat(queue.list(JobFilter.forPr(8113))).isEmpty();

        // Reads leave the history, the threads and the edits as they were
        for (String uri : List.of(
                "/api/findings/" + key + "/thread",
                "/api/findings/" + key + "/events",
                "/api/prs/8113/activity",
                "/api/prs/8113/findings")) {
            long was = changes();
            assertThat(mvc.get()
                            .uri(uri)
                            .header("Host", "127.0.0.1:7779")
                            .exchange()
                            .getResponse()
                            .getStatus())
                    .as(uri)
                    .isEqualTo(200);
            assertThat(changes()).as(uri).isEqualTo(was);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Rows of the history, the threads and the edits: what a mutation changes. */
    private long changes() {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        long total = 0;
        for (String table : List.of("finding_event", "finding_change", "thread_message", "pending_edit", "job")) {
            total = total * 1_000_003
                    + jdbc.sql("SELECT COUNT(*) FROM " + table)
                            .query(Long.class)
                            .single();
        }
        return total;
    }

    private String propose(int pr, String key, ProposalSubmission proposal) {
        FindingKey finding = FindingKey.of(key);
        String message = threads.of(finding).stream()
                .filter(m -> m.author().kind() == Author.Kind.USER)
                .reduce((a, b) -> b)
                .map(m -> m.id())
                .orElseGet(() -> postMessage(key, "{\"text\":\"What do you think?\",\"ask\":false}")
                        .json()
                        .get("message")
                        .get("id")
                        .asString());
        AskScope scope =
                new AskScope(JobId.of(ids.next()), PrNumber.of(pr), sha("base"), sha("head"), finding, message);
        AskResult result = sink.propose(scope, proposal);
        assertThat(result).as(result.toString()).isInstanceOf(AskResult.Accepted.class);
        sink.seal(scope.job());
        return ((AskResult.Accepted) result).id();
    }

    private Api.Response rollback(String key, String body) {
        return api().post("/api/findings/{key}/rollback", "/api/findings/" + key + "/rollback", body);
    }

    private List<String> activityIds(int pr, int limit, String query) {
        List<String> out = new ArrayList<>();
        api().get("/api/prs/{n}/activity", "/api/prs/" + pr + "/activity?limit=" + limit + query)
                .json()
                .get("items")
                .forEach(item -> out.add(itemId(item)));
        return out;
    }

    private static String itemId(JsonNode item) {
        return item.get("type").asString().equals("EVENT")
                ? "E:" + item.get("event").get("id").asString()
                : "R:"
                        + item.get("run")
                                .path("job")
                                .asString(item.get("run").get("date").asString());
    }

    private void refused(String key, String code) {
        int size = threads.size(FindingKey.of(key));
        long jobs = queue.list(JobFilter.all()).size();
        Api.Response response = postMessage(key, "{\"text\":\"Please look again.\",\"ask\":true}");
        assertThat(response.status()).as(response.body()).isEqualTo(409);
        assertThat(response.json().get("code").asString()).isEqualTo(code);
        assertThat(threads.size(FindingKey.of(key))).as("nothing posted").isEqualTo(size);
        assertThat(queue.list(JobFilter.all())).as("nothing enqueued").hasSize((int) jobs);
    }

    /** Spends {@code usd} of the cost cap of the PR's latest synced head. */
    private void spend(int pr, String usd) {
        JdbcClient.create(dataSource)
                .sql("""
                        INSERT INTO cost_ledger (pr_number, head_sha, job_id, job_type, cost_usd, recorded_at)
                        VALUES (?, ?, ?, 'REVIEW', ?, ?)
                        """)
                .params(pr, sha("head").hex(), ids.next(), Double.parseDouble(usd), SYNCED.toString())
                .update();
    }

    private String addFinding(int pr) {
        String body = "{\"severity\":\"WARNING\",\"title\":\"Human\",\"where\":\"`" + WorkspaceFixture.SERVICE
                + ":5`\",\"what\":\"It is wrong.\",\"failure\":\"It fails.\",\"rule\":\"Correctness\","
                + "\"anchor\":{\"path\":\"" + WorkspaceFixture.SERVICE
                + "\",\"side\":\"HEAD\",\"lines\":{\"start\":5,\"end\":5}}}";
        Api.Response added = api().post("/api/prs/{n}/findings", "/api/prs/" + pr + "/findings", body);
        assertThat(added.status()).as(added.body()).isEqualTo(201);
        return added.json().get("key").asString();
    }

    private Api.Response postMessage(String key, String body) {
        return api().post("/api/findings/{key}/thread/messages", "/api/findings/" + key + "/thread/messages", body);
    }

    private JsonNode thread(String key) {
        Api.Response response = api().get("/api/findings/{key}/thread", "/api/findings/" + key + "/thread");
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json();
    }

    private Path seed(int pr) {
        snapshots.save(snapshot(pr, "head", SYNCED));
        try {
            String text = Files.readString(FIXTURE).replace("301", String.valueOf(pr));
            Path file = WorkspaceFixture.writeReviewFile(REVIEWS, pr, text);
            var view =
                    ReviewFileParser.create().parse(file).file().orElseThrow().buildView();
            FindingsModule.merger(dataSource, ids).mergeAndPersist(PrNumber.of(pr), view, JobId.of(ids.next()));
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private JsonNode finding(int pr, String fileId) {
        JsonNode all = api().get("/api/prs/{n}/findings", "/api/prs/" + pr + "/findings")
                .json();
        return StreamSupport.stream(all.spliterator(), false)
                .filter(f -> f.path("fileId").asString("").equals(fileId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + fileId));
    }

    private String key(int pr, String fileId) {
        return finding(pr, fileId).get("key").asString();
    }

    private String exportAndWait(int pr) {
        Api.Response started = api().post("/api/prs/{n}/export", "/api/prs/" + pr + "/export", null);
        assertThat(started.status()).as(started.body()).isEqualTo(202);
        JobId job = JobId.of(started.json().get("id").asString());
        await(
                "the export to finish",
                () -> queue.findById(job).orElseThrow().status().isTerminal());
        var done = queue.findById(job).orElseThrow();
        return done.status() + done.error().orElse("");
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String json(String text) {
        return tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(text);
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-threads-api").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
