package dev.joao.skeptic.app.api.findings;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.HOSTILE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.stream.StreamSupport;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * Human edits and export over the real findings module and exporter, with only the skill's linter faked
 * ({@link WorkspaceFixture.FakeLint}). Each test seeds its own PR from {@code fixtures/findings/NO-ISSUE_pr_301_review.md}
 * (301-W1, 301-W2 and 301-S1 open, 301-W3 fixed), renumbered, merged as a review would. Every response is checked
 * against the contract.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(WorkspaceFixture.Beans.class)
class EditsApiTest {

    private static final Instant SYNCED = Instant.parse("2026-12-01T10:00:00Z");
    private static final Path REVIEWS = tempDir();
    private static final Path FIXTURE = Path.of("../../fixtures/findings/NO-ISSUE_pr_301_review.md");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("skeptic.review.reviews-dir", REVIEWS::toString);
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    SubmissionSink sink;

    @Autowired
    UlidGenerator ids;

    @Autowired
    DataSource dataSource;

    @Autowired
    JobQueue queue;

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
    }

    @Test
    void voidSeverityAndTextArePendingWithTheirPayloadsAndExportWritesThem() throws IOException {
        Path file = seed(7901, "");
        String w1 = key(7901, "7901-W1");
        String w2 = key(7901, "7901-W2");
        String s1 = key(7901, "7901-S1");

        String reason = "Wrong: <script>alert(1)</script> & <b>bold</b>";
        JsonNode voided = patch(w1, "{\"void\":{\"reason\":\"" + reason + "\"}}", 200);
        JsonNode edit = voided.get("pendingEdits").get(0);
        assertThat(edit.get("kind").asString()).isEqualTo("void");
        assertThat(edit.get("payload").get("reason").asString()).isEqualTo(reason);
        assertThat(edit.get("by").asString()).isEqualTo(EditsController.BY);

        JsonNode severity =
                patch(w2, "{\"severity\":\"BLOCKER\"}", 200).get("pendingEdits").get(0);
        assertThat(severity.get("kind").asString()).isEqualTo("severity");
        assertThat(severity.get("payload").get("from").asString()).isEqualTo("WARNING");
        assertThat(severity.get("payload").get("severity").asString()).isEqualTo("BLOCKER");

        JsonNode text = patch(s1, "{\"text\":{\"what\":\"The key joins tenant and name.\"}}", 200)
                .get("pendingEdits")
                .get(0)
                .get("payload");
        assertThat(text.propertyNames()).containsExactly("what");

        // The list shows the same pending edits
        JsonNode listed = finding(7901, "7901-W2");
        assertThat(listed.get("pendingEdits")
                        .get(0)
                        .get("payload")
                        .get("severity")
                        .asString())
                .isEqualTo("BLOCKER");

        assertThat(exportAndWait(7901)).isEqualTo("SUCCEEDED");

        String written = Files.readString(file);
        assertThat(written).contains("- human pass @ ").contains("The key joins tenant and name.");
        assertThat(written).doesNotContain("##### 7901-W1 - ");
        assertThat(written).contains("| 7901-W1 | Voided |");
        assertThat(finding(7901, "7901-W2").get("pendingEdits").size()).isZero();

        // Everything was written: a second export has nothing to do
        JsonNode nothing = refusal(7901, "NOTHING_PENDING");
        assertThat(nothing.get("detail").asString()).contains("no pending edits");
    }

    @Test
    void anAddedFindingIsAHumanDraftUntilExportGivesItAnId() {
        seed(7902, "");

        Api.Response added = add(7902, newFinding("WARNING", "\"failure\":\"It breaks.\","), SERVICE, "HEAD", 5, 6);
        assertThat(added.status()).as(added.body()).isEqualTo(201);
        JsonNode finding = added.json();
        assertThat(finding.get("origin").asString()).isEqualTo("HUMAN");
        assertThat(finding.get("status").asString()).isEqualTo("DRAFT");
        assertThat(finding.has("fileId")).isFalse();
        JsonNode anchor = finding.get("anchors").get(0);
        assertThat(anchor.get("commit").asString()).isEqualTo(sha("head").hex());
        assertThat(anchor.get("lines").get("end").asInt()).isEqualTo(6);
        JsonNode payload = finding.get("pendingEdits").get(0).get("payload");
        assertThat(finding.get("pendingEdits").get(0).get("kind").asString()).isEqualTo("add");
        assertThat(payload.get("where").asString()).isEqualTo("`" + SERVICE + ":5-6`");
        assertThat(payload.get("failure").asString()).isEqualTo("It breaks.");
        assertThat(payload.get("anchor").get("path").asString()).isEqualTo(SERVICE);

        // A base-side finding is pinned at the merge-base
        Api.Response base = add(7902, newFinding("NIT", ""), "src/main/java/a/Gone.java", "BASE", 2, 2);
        assertThat(base.json().get("anchors").get(0).get("commit").asString())
                .isEqualTo(sha("base").hex());
        assertThat(base.json().get("pendingEdits").get(0).get("payload").has("failure"))
                .isFalse();

        assertThat(exportAndWait(7902)).isEqualTo("SUCCEEDED");
        JsonNode exported = StreamSupport.stream(findings(7902).spliterator(), false)
                .filter(f -> f.get("origin").asString().equals("HUMAN"))
                .toList()
                .getFirst();
        assertThat(exported.get("fileId").asString()).isEqualTo("7902-W4");
        assertThat(exported.get("status").asString()).isEqualTo("OPEN");
    }

    @Test
    void anAddWithMissingOrBadFieldsIsABadRequest() {
        seed(7903, "");
        int before = findings(7903).size();
        String anchor =
                ",\"anchor\":{\"path\":\"" + SERVICE + "\",\"side\":\"HEAD\",\"lines\":{\"start\":1,\"end\":1}}}";

        Api.Response missing = api.post(
                "/api/prs/{n}/findings",
                "/api/prs/7903/findings",
                "{\"severity\":\"WARNING\",\"title\":\"t\"" + anchor);
        assertThat(missing.status()).isEqualTo(400);
        assertThat(missing.json().get("errors").toString())
                .contains("where is required", "what is required", "rule is required");

        // Rules the findings module checks: Failure outside Nitpicks, one line, ids of this PR only, existing lines
        assertThat(add(7903, newFinding("WARNING", ""), SERVICE, "HEAD", 1, 1).status())
                .isEqualTo(400);
        assertThat(add(7903, newFinding("NIT", "\"failure\":\"a\\nb\","), SERVICE, "HEAD", 1, 1)
                        .status())
                .isEqualTo(400);
        assertThat(add(7903, newFinding("NIT", "\"failure\":\"Same as 17000-B2\","), SERVICE, "HEAD", 1, 1)
                        .status())
                .isEqualTo(400);
        assertThat(add(7903, newFinding("NIT", ""), SERVICE, "HEAD", 900, 901).status())
                .isEqualTo(400);
        assertThat(add(7903, newFinding("NIT", ""), "../x", "HEAD", 1, 1).status())
                .isEqualTo(400);
        assertThat(add(7903, newFinding("NIT", ""), SERVICE, "LEFT", 1, 1).status())
                .isEqualTo(400);
        assertThat(add(7903, newFinding("NIT", ""), SERVICE, "HEAD", 3, 2).status())
                .isEqualTo(400);
        assertThat(add(7999, newFinding("NIT", ""), SERVICE, "HEAD", 1, 1).status())
                .as("an unknown PR")
                .isEqualTo(404);
        assertThat(findings(7903).size()).as("nothing was added").isEqualTo(before);
    }

    @Test
    void aBodyOrAnUnknownFieldIsRefusedAndNothingIsRecorded() {
        seed(7911, "");
        WorkspaceFixture.submit(sink, JobId.of(ids.next()), 7911, "head", "W9", SERVICE, Side.HEAD, 5);
        String w1 = key(7911, "7911-W1");
        String draft = key(7911, "7911-W9");
        int before = findings(7911).size();

        // A title edit with a body was recorded with the body dropped (A-1)
        Api.Response text = api.patch(
                "/api/findings/{key}", "/api/findings/" + w1, "{\"text\":{\"title\":\"New\",\"body\":\"Lost\"}}");
        assertThat(text.status()).as(text.body()).isEqualTo(400);
        assertThat(text.json().get("errors").toString()).contains("body");

        Api.Response added = add(7911, newFinding("NIT", "\"body\":\"Lost\","), SERVICE, "HEAD", 1, 1);
        assertThat(added.status()).as(added.body()).isEqualTo(400);
        assertThat(added.json().get("errors").toString()).contains("body");

        String fields = "\"where\":\"`" + SERVICE + ":5`\",\"what\":\"It is wrong.\",\"failure\":\"It fails.\","
                + "\"rule\":\"Correctness\",\"title\":\"Finding W9\"";
        Api.Response accepted = api.patch(
                "/api/findings/{key}", "/api/findings/" + draft, "{\"accept\":{" + fields + ",\"body\":\"x\"}}");
        assertThat(accepted.status()).as(accepted.body()).isEqualTo(400);
        assertThat(api.patch(
                                "/api/findings/{key}",
                                "/api/findings/" + w1,
                                "{\"void\":{\"reason\":\"r\",\"why\":\"x\"}}")
                        .status())
                .isEqualTo(400);

        assertThat(finding(7911, "7911-W1").get("pendingEdits").size()).isZero();
        assertThat(findings(7911).size()).as("nothing was added").isEqualTo(before);
    }

    @Test
    void anAgentDraftIsAcceptedWithTheSkillsFields() {
        seed(7904, "");
        WorkspaceFixture.submit(sink, JobId.of(ids.next()), 7904, "head", "W9", SERVICE, Side.HEAD, 5);
        String draft = key(7904, "7904-W9");

        Api.Response bare = api.patch("/api/findings/{key}", "/api/findings/" + draft, "{\"accept\":true}");
        assertThat(bare.status()).isEqualTo(400);
        assertThat(bare.json().get("errors").get(0).asString()).contains("where");
        assertThat(api.patch("/api/findings/{key}", "/api/findings/" + draft, "{\"accept\":{\"where\":\"w\"}}")
                        .status())
                .isEqualTo(400);

        String fields = "\"where\":\"`" + SERVICE + ":5`\",\"what\":\"It is wrong.\",\"failure\":\"It fails.\","
                + "\"rule\":\"Correctness\"";
        // The draft's own title has a line separator in it, so it can't be written as it is
        Api.Response ownTitle =
                api.patch("/api/findings/{key}", "/api/findings/" + draft, "{\"accept\":{" + fields + "}}");
        assertThat(ownTitle.status()).isEqualTo(400);
        assertThat(ownTitle.json().get("errors").get(0).asString()).contains("title must be one line");

        JsonNode accepted = patch(draft, "{\"accept\":{\"title\":\"Finding W9\"," + fields + "}}", 200);
        JsonNode payload = accepted.get("pendingEdits").get(0).get("payload");
        assertThat(accepted.get("pendingEdits").get(0).get("kind").asString()).isEqualTo("accept");
        assertThat(payload.get("title").asString()).isEqualTo("Finding W9");
        assertThat(payload.get("rule").asString()).isEqualTo("Correctness");

        // A second accept, or a void of a draft, is not allowed
        assertThat(api.patch(
                                "/api/findings/{key}",
                                "/api/findings/" + draft,
                                "{\"accept\":{\"title\":\"t\",\"where\":\"w\","
                                        + "\"what\":\"w\",\"failure\":\"f\",\"rule\":\"r\"}}")
                        .status())
                .isEqualTo(409);
        assertThat(api.patch("/api/findings/{key}", "/api/findings/" + draft, "{\"void\":{\"reason\":\"no\"}}")
                        .status())
                .isEqualTo(409);

        assertThat(exportAndWait(7904)).isEqualTo("SUCCEEDED");
        // Written with the next free id for its letter: the agent's W9 was never in the file
        JsonNode written = StreamSupport.stream(findings(7904).spliterator(), false)
                .filter(f -> f.get("key").asString().equals(draft))
                .findFirst()
                .orElseThrow();
        assertThat(written.get("status").asString()).isEqualTo("OPEN");
        assertThat(written.get("fileId").asString()).isEqualTo("7904-W4");
    }

    @Test
    void anEditIsOneActionOnAKnownFinding() {
        seed(7905, "");
        String w1 = key(7905, "7905-W1");

        for (String body : List.of(
                "{}",
                "{\"severity\":\"BLOCKER\",\"void\":{\"reason\":\"x\"}}",
                "{\"delete\":true}",
                "{\"severity\":\"HUGE\"}",
                "{\"text\":{}}",
                "{\"text\":{\"body\":\"only the old body\"}}",
                "{\"text\":{\"title\":7}}",
                "{\"void\":{}}",
                "[]")) {
            assertThat(api.patch("/api/findings/{key}", "/api/findings/" + w1, body)
                            .status())
                    .as(body)
                    .isEqualTo(400);
        }
        assertThat(api.patch(
                                "/api/findings/{key}",
                                "/api/findings/01ARZ3NDEKTSV4RRFFQ69G5FAV",
                                "{\"severity\":\"NIT\"}")
                        .status())
                .isEqualTo(404);
        assertThat(api.patch("/api/findings/{key}", "/api/findings/not-a-key", "{\"severity\":\"NIT\"}")
                        .status())
                .isEqualTo(404);

        // A field marker in a line would read as a second field
        assertThat(api.patch(
                                "/api/findings/{key}",
                                "/api/findings/" + w1,
                                "{\"text\":{\"what\":\"x **Status:** Fixed\"}}")
                        .status())
                .isEqualTo(400);
        assertThat(finding(7905, "7905-W1").get("pendingEdits").size()).isZero();
    }

    @Test
    void undoRemovesAPendingEditAndAnUndoneAddRemovesTheFinding() {
        seed(7906, "");
        String w2 = key(7906, "7906-W2");
        String edit = patch(w2, "{\"severity\":\"NIT\"}", 200)
                .get("pendingEdits")
                .get(0)
                .get("id")
                .asString();

        Api.Response undone = api.post("/api/edits/{id}/undo", "/api/edits/" + edit + "/undo", null);
        assertThat(undone.status()).isEqualTo(200);
        assertThat(undone.json().get("kind").asString()).isEqualTo("severity");
        assertThat(finding(7906, "7906-W2").get("pendingEdits").size()).isZero();
        assertThat(api.post("/api/edits/{id}/undo", "/api/edits/" + edit + "/undo", null)
                        .status())
                .as("already undone")
                .isEqualTo(409);
        assertThat(api.post("/api/edits/{id}/undo", "/api/edits/01ARZ3NDEKTSV4RRFFQ69G5FAV/undo", null)
                        .status())
                .isEqualTo(404);
        assertThat(api.post("/api/edits/{id}/undo", "/api/edits/nope/undo", null)
                        .status())
                .isEqualTo(404);

        int before = findings(7906).size();
        JsonNode added = add(7906, newFinding("NIT", ""), SERVICE, "HEAD", 1, 1).json();
        String add = added.get("pendingEdits").get(0).get("id").asString();
        assertThat(findings(7906).size()).isEqualTo(before + 1);
        assertThat(api.post("/api/edits/{id}/undo", "/api/edits/" + add + "/undo", null)
                        .status())
                .isEqualTo(200);
        assertThat(findings(7906).size()).isEqualTo(before);
    }

    @Test
    void aLintFailingFileIsReadOnlyAndRefusesExportWithTheSameErrors() {
        seed(7907, "LINT-FAIL");
        patch(key(7907, "7907-W2"), "{\"severity\":\"NIT\"}", 200);

        JsonNode file =
                api.get("/api/prs/{n}/review-file", "/api/prs/7907/review-file").json();
        assertThat(file.get("readOnly").asBoolean()).isTrue();
        JsonNode refusal = refusal(7907, "LINT_FAILED");
        assertThat(refusal.get("errors")).isEqualTo(file.get("lint").get("errors"));
        assertThat(refusal.get("errors").get(0).asString()).isEqualTo("R022 line 3: " + HOSTILE);
        assertThat(finding(7907, "7907-W2").get("pendingEdits").size())
                .as("still pending")
                .isEqualTo(1);
    }

    @Test
    void anExportThatCannotBeBuiltIsRefusedWithItsReasons() throws IOException {
        seed(7908, "LINT-UNAVAILABLE");
        patch(key(7908, "7908-W2"), "{\"severity\":\"NIT\"}", 200);
        JsonNode unavailable = refusal(7908, "EXPORT_REFUSED");
        assertThat(unavailable.get("errors").get(0).asString()).contains("linter could not run");
        assertThat(api.get("/api/prs/{n}/review-file", "/api/prs/7908/review-file")
                        .json()
                        .get("readOnly")
                        .asBoolean())
                .as("a linter that can't run is no lint failure")
                .isFalse();

        // No review file at all
        Files.delete(REVIEWS.resolve("NO-ISSUE_pr_7908_review.md"));
        assertThat(refusal(7908, "EXPORT_REFUSED").get("errors").get(0).asString())
                .contains("has no review file");
        assertThat(api.post("/api/prs/{n}/export", "/api/prs/7999/export", null).status())
                .isEqualTo(404);
    }

    @Test
    void anExportWhoseResultFailsTheLintWritesNothingAndKeepsTheEdits() throws IOException {
        Path file = seed(7909, "EXPORT-LINT-FAIL");
        byte[] before = Files.readAllBytes(file);
        patch(key(7909, "7909-W2"), "{\"severity\":\"NIT\"}", 200);

        Api.Response started = api.post("/api/prs/{n}/export", "/api/prs/7909/export", null);
        assertThat(started.status()).isEqualTo(202);
        JsonNode job = awaitJob(started.json().get("id").asString());
        assertThat(job.get("status").asString()).isEqualTo("NEEDS_ATTENTION");
        assertThat(job.get("error").asString()).contains("failed the linter", "R041 line 9: exported badly");
        assertThat(Files.readAllBytes(file)).isEqualTo(before);
        assertThat(finding(7909, "7909-W2").get("pendingEdits").size()).isEqualTo(1);
    }

    @Test
    void aWriterOfTheFileInTheQueueMakesTheExportWait() {
        // A carry forward writes the file too (wave UXa review, UX-3 smaller): the writers are JobType's own
        assertThat(EditsController.WRITERS)
                .containsExactlyInAnyOrder(
                        dev.joao.skeptic.core.job.JobType.EXPORT,
                        dev.joao.skeptic.core.job.JobType.REVIEW,
                        dev.joao.skeptic.core.job.JobType.CARRY_FORWARD);
        assertThat(EditsController.busy(List.of(JobsForTest.job("CARRY_FORWARD", "QUEUED"))))
                .isTrue();
        assertThat(EditsController.busy(List.of(JobsForTest.job("EXPORT", "RUNNING"))))
                .isTrue();
        assertThat(EditsController.busy(List.of(JobsForTest.job("REVIEW", "QUEUED"))))
                .isTrue();
        assertThat(EditsController.busy(List.of(JobsForTest.job("EXPORT", "SUCCEEDED"))))
                .isFalse();
        assertThat(EditsController.busy(List.of(JobsForTest.job("SYNC", "RUNNING"))))
                .isFalse();
        assertThat(EditsController.busy(List.of())).isFalse();
    }

    @Test
    void aReviewThatCanStillBeResumedHoldsTheExport() throws IOException {
        seed(7912, "");
        patch(key(7912, "7912-W2"), "{\"severity\":\"NIT\"}", 200);
        Instant then = Instant.parse("2026-12-02T10:00:00Z");
        String review = insertReview(7912, "BUDGET_EXCEEDED", then);

        // The same check and code as the export job (ResumableReviews)
        JsonNode refused = refusal(7912, "REVIEW_RESUMABLE");
        assertThat(refused.get("detail").asString()).contains("can still be resumed");
        assertThat(refused.get("errors").get(0).asString()).contains(review, "BUDGET_EXCEEDED", "PROMOTION_CONFLICT");

        // A newer review supersedes it: resuming the old one is no longer the way on
        insertReview(7912, "SUCCEEDED", then.plusSeconds(60));
        assertThat(exportAndWait(7912)).isEqualTo("SUCCEEDED");
    }

    @Test
    void anExportSaysWhichEditsLapsedBecauseTheFileClosedTheirFinding() throws IOException {
        Path file = seed(7913, "");
        patch(key(7913, "7913-W2"), "{\"severity\":\"NIT\"}", 200);
        patch(key(7913, "7913-S1"), "{\"void\":{\"reason\":\"Strings are fine\"}}", 200);
        // A re-review took 7913-W2 out of Findings after the edit was made
        String text = Files.readString(file);
        int from = text.indexOf("##### 7913-W2");
        int to = text.indexOf("#### Suggestions");
        String closed = (text.substring(0, from) + text.substring(to))
                .replace("| 7913-W2 | Open | The size check only logs |", "| 7913-W2 | Fixed | Now bounded |");
        Files.writeString(file, closed);

        Api.Response started = api.post("/api/prs/{n}/export", "/api/prs/7913/export", null);
        assertThat(started.status()).as(started.body()).isEqualTo(202);
        JsonNode job = awaitJob(started.json().get("id").asString());

        assertThat(job.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(job.get("outcome").asString())
                .contains("EXPORTED", "1 edit(s) written", "1 edit(s) lapsed", "7913-W2 is no longer in the Findings");
        assertThat(Files.readString(file)).contains("| 7913-S1 | Voided |");
    }

    /**
     * F13-5: a stopped review that holds the export can be dismissed, which ends it CANCELLED for good, and the
     * export then runs. A review that is not stopped can't be dismissed.
     */
    @Test
    void aStoppedReviewIsDismissedAndTheExportRuns() throws IOException {
        seed(7914, "");
        patch(key(7914, "7914-W2"), "{\"severity\":\"NIT\"}", 200);
        String review = insertReview(7914, "INTERRUPTED", Instant.parse("2026-12-02T10:00:00Z"));
        JsonNode refused = refusal(7914, "REVIEW_RESUMABLE");
        assertThat(refused.get("errors").get(0).asString()).contains("dismiss");
        // F17-2: the refusal names its job as a field, so the UI dismisses that one and no other
        assertThat(refused.get("job").asString()).isEqualTo(review);

        Api.Response dismissed = api.post("/api/jobs/{id}/dismiss", "/api/jobs/" + review + "/dismiss", null);
        assertThat(dismissed.status()).as(dismissed.body()).isEqualTo(202);
        assertThat(dismissed.json().get("status").asString()).isEqualTo("CANCELLED");
        assertThat(dismissed.json().get("error").asString()).startsWith("DISMISSED: ");
        JsonNode detail = api.get("/api/jobs/{id}", "/api/jobs/" + review).json();
        assertThat(StreamSupport.stream(detail.get("recentEvents").spliterator(), false)
                        .map(e -> e.get("type").asString()))
                .contains("dismissed");

        Api.Response again = api.post("/api/jobs/{id}/dismiss", "/api/jobs/" + review + "/dismiss", null);
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.json().get("detail").asString()).contains("CANCELLED");

        String done = insertReview(7914, "SUCCEEDED", Instant.parse("2026-12-02T11:00:00Z"));
        assertThat(api.post("/api/jobs/{id}/dismiss", "/api/jobs/" + done + "/dismiss", null)
                        .status())
                .isEqualTo(409);
        assertThat(api.post("/api/jobs/{id}/dismiss", "/api/jobs/01ARZ3NDEKTSV4RRFFQ69G5FAV/dismiss", null)
                        .status())
                .isEqualTo(404);

        assertThat(exportAndWait(7914)).isEqualTo("SUCCEEDED");
    }

    /**
     * F17-3: the bar asks for the lapsed edits only, so later edits never push a lapse out of its window, and a
     * finding embeds only its newest closed edits, not every one ever.
     */
    @Test
    void lapsedEditsAreServedOnTheirOwnAndAFindingCarriesOnlyItsNewestClosedEdits() throws IOException {
        Path file = seed(7917, "");
        String w2 = key(7917, "7917-W2");
        String w1 = key(7917, "7917-W1");
        patch(w2, "{\"severity\":\"NIT\"}", 200);
        String text = Files.readString(file);
        Files.writeString(
                file,
                (text.substring(0, text.indexOf("##### 7917-W2")) + text.substring(text.indexOf("#### Suggestions")))
                        .replace("| 7917-W2 | Open | The size check only logs |", "| 7917-W2 | Fixed | Now bounded |"));
        assertThat(exportAndWait(7917)).isEqualTo("SUCCEEDED");
        // Later edits, each replacing the one before: closed after the lapse
        int edits = FindingsController.FINDING_CLOSED_EDITS + 2;
        for (int i = 0; i < edits; i++) {
            patch(w1, "{\"severity\":\"" + (i % 2 == 0 ? "NIT" : "SUGGESTION") + "\"}", 200);
        }

        JsonNode all = api.get("/api/prs/{n}/closed-edits", "/api/prs/7917/closed-edits?limit=3")
                .json();
        assertThat(all).hasSize(3);
        assertThat(StreamSupport.stream(all.spliterator(), false)
                        .map(e -> e.get("lapsed").asBoolean()))
                .as("the newest closed edits are the replaced ones")
                .containsOnly(false);

        Api.Response lapsed = api.get("/api/prs/{n}/closed-edits", "/api/prs/7917/closed-edits?lapsed=true&limit=1");
        assertThat(lapsed.status()).as(lapsed.body()).isEqualTo(200);
        assertThat(lapsed.json()).hasSize(1);
        assertThat(lapsed.json().get(0).get("finding").asString()).isEqualTo(w2);
        assertThat(lapsed.json().get(0).get("lapsed").asBoolean()).isTrue();

        JsonNode onW1 = finding(7917, "7917-W1").get("closedEdits");
        assertThat(onW1).hasSize(FindingsController.FINDING_CLOSED_EDITS);
    }

    /**
     * F13-2: the edits an export closed are served with how they ended, per PR and on their finding: a lapsed edit
     * with its reason, an exported one with its job.
     */
    @Test
    void closedEditsAreServedWithTheReasonALapsedOneEnded() throws IOException {
        Path file = seed(7915, "");
        String w2 = key(7915, "7915-W2");
        String s1 = key(7915, "7915-S1");
        patch(w2, "{\"severity\":\"NIT\"}", 200);
        patch(s1, "{\"void\":{\"reason\":\"Strings are fine\"}}", 200);
        String text = Files.readString(file);
        int from = text.indexOf("##### 7915-W2");
        int to = text.indexOf("#### Suggestions");
        Files.writeString(
                file,
                (text.substring(0, from) + text.substring(to))
                        .replace("| 7915-W2 | Open | The size check only logs |", "| 7915-W2 | Fixed | Now bounded |"));
        Api.Response started = api.post("/api/prs/{n}/export", "/api/prs/7915/export", null);
        assertThat(started.status()).as(started.body()).isEqualTo(202);
        String job = started.json().get("id").asString();
        awaitJob(job);

        Api.Response closed = api.get("/api/prs/{n}/closed-edits", "/api/prs/7915/closed-edits");
        assertThat(closed.status()).as(closed.body()).isEqualTo(200);
        assertThat(closed.json()).hasSize(2);
        JsonNode lapsed = StreamSupport.stream(closed.json().spliterator(), false)
                .filter(e -> e.get("finding").asString().equals(w2))
                .findFirst()
                .orElseThrow();
        assertThat(lapsed.get("kind").asString()).isEqualTo("severity");
        assertThat(lapsed.get("state").asString()).isEqualTo("REPLACED");
        assertThat(lapsed.get("lapsed").asBoolean()).isTrue();
        assertThat(lapsed.get("reason").asString()).contains("7915-W2", "no longer in the Findings");
        assertThat(lapsed.get("closedBy").asString()).isEqualTo(job);
        assertThat(lapsed.has("closedAt")).isTrue();
        JsonNode exported = StreamSupport.stream(closed.json().spliterator(), false)
                .filter(e -> e.get("finding").asString().equals(s1))
                .findFirst()
                .orElseThrow();
        assertThat(exported.get("state").asString()).isEqualTo("EXPORTED");
        assertThat(exported.get("lapsed").asBoolean()).isFalse();
        assertThat(exported.has("reason")).isFalse();
        assertThat(exported.get("exportedBy").asString()).isEqualTo(job);

        JsonNode onFinding = StreamSupport.stream(findings(7915).spliterator(), false)
                .filter(f -> f.get("key").asString().equals(w2))
                .findFirst()
                .orElseThrow()
                .get("closedEdits");
        assertThat(onFinding).hasSize(1);
        assertThat(onFinding.get(0).get("reason").asString()).contains("no longer in the Findings");
        assertThat(api.get("/api/prs/{n}/closed-edits", "/api/prs/7916/closed-edits")
                        .status())
                .isEqualTo(404);
    }

    // ------------------------------------------------------------------ helpers

    /** A review job and its run as they would be left, with a run directory, without running anything. */
    private String insertReview(int pr, String status, Instant created) throws IOException {
        String id = ids.next();
        Path run = Files.createDirectories(
                REVIEWS.resolveSibling(REVIEWS.getFileName() + "-runs").resolve(id));
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                                         created_at, finished_at)
                        VALUES (?, 'REVIEW', ?, ?, '{}', 'h', ?, 1, ?, ?)
                        """)
                .params(id, pr, sha("head").hex(), status, created.toString(), created.toString())
                .update();
        jdbc.sql("""
                        INSERT INTO review_run (job_id, pr, head_sha, merge_base, run_dir, status, started_at,
                                                finished_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(
                        id,
                        pr,
                        sha("head").hex(),
                        sha("base").hex(),
                        run.toString(),
                        status,
                        created.toString(),
                        created.toString())
                .update();
        return id;
    }

    /** The 301 fixture renumbered as {@code pr}, with {@code marker} in its summary, merged as a review would. */
    private Path seed(int pr, String marker) {
        snapshots.save(snapshot(pr, "head", SYNCED));
        try {
            String text = Files.readString(FIXTURE)
                    .replace("301", String.valueOf(pr))
                    .replace("The PR caches tenant settings", marker + " The PR caches tenant settings");
            Path file = WorkspaceFixture.writeReviewFile(REVIEWS, pr, text);
            var view =
                    ReviewFileParser.create().parse(file).file().orElseThrow().buildView();
            FindingsModule.merger(dataSource, ids).mergeAndPersist(PrNumber.of(pr), view, JobId.of(ids.next()));
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private JsonNode findings(int pr) {
        return api.get("/api/prs/{n}/findings", "/api/prs/" + pr + "/findings").json();
    }

    private JsonNode finding(int pr, String fileId) {
        return StreamSupport.stream(findings(pr).spliterator(), false)
                .filter(f -> f.path("fileId").asString("").equals(fileId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + fileId));
    }

    private String key(int pr, String fileId) {
        return finding(pr, fileId).get("key").asString();
    }

    private JsonNode patch(String key, String body, int status) {
        Api.Response response = api.patch("/api/findings/{key}", "/api/findings/" + key, body);
        assertThat(response.status()).as(response.body()).isEqualTo(status);
        return response.json();
    }

    private static String newFinding(String severity, String failure) {
        return "{\"severity\":\"" + severity + "\",\"title\":\"Human " + severity + "\",\"where\":\"`" + SERVICE
                + ":5-6`\",\"what\":\"It does the wrong thing.\"," + failure + "\"rule\":\"Correctness\"";
    }

    private Api.Response add(int pr, String finding, String path, String side, int start, int end) {
        String body = finding + ",\"anchor\":{\"path\":\"" + path + "\",\"side\":\"" + side + "\",\"lines\":{\"start\":"
                + start + ",\"end\":" + end + "}}}";
        return api.post("/api/prs/{n}/findings", "/api/prs/" + pr + "/findings", body);
    }

    private JsonNode refusal(int pr, String code) {
        Api.Response response = api.post("/api/prs/{n}/export", "/api/prs/" + pr + "/export", null);
        assertThat(response.status()).as(response.body()).isEqualTo(409);
        assertThat(response.json().get("code").asString()).isEqualTo(code);
        return response.json();
    }

    private String exportAndWait(int pr) {
        Api.Response started = api.post("/api/prs/{n}/export", "/api/prs/" + pr + "/export", null);
        assertThat(started.status()).as(started.body()).isEqualTo(202);
        assertThat(started.json().get("type").asString()).isEqualTo("EXPORT");
        JsonNode job = awaitJob(started.json().get("id").asString());
        return job.get("status").asString() + job.path("error").asString("");
    }

    private JsonNode awaitJob(String id) {
        JobId job = JobId.of(id);
        await(
                "the export to finish",
                () -> queue.findById(job).orElseThrow().status().isTerminal());
        return api.get("/api/jobs/{id}", "/api/jobs/" + id).json();
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-edits").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
