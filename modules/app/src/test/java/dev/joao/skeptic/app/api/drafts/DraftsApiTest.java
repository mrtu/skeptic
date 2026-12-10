package dev.joao.skeptic.app.api.drafts;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.ADDED;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.GONE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.HOSTILE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.reviewFile;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.writeReviewFile;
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
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The draft endpoints over the real findings module, the repository in memory and a review file in a temporary
 * reviews directory. Every response is checked against the contract. Each test seeds its own PR: a review with 79xx-W1
 * submitted at {@code Service.java:5} and merged, and 79xx-W2 in the file only, with no anchor.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(WorkspaceFixture.Beans.class)
class DraftsApiTest {

    private static final Instant SYNCED = Instant.parse("2026-12-01T10:00:00Z");
    private static final Path REVIEWS = tempDir();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String GET = "/api/prs/{n}/draft";
    private static final String REGENERATE = "/api/prs/{n}/draft/regenerate";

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

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
    }

    private void seed(int pr, String summary) {
        snapshots.save(snapshot(pr, "head", SYNCED));
        JobId job = JobId.of(ids.next());
        WorkspaceFixture.submit(sink, job, pr, "head", "W1", SERVICE, Side.HEAD, 5);
        Path file = writeReviewFile(REVIEWS, pr, reviewFile(pr, summary, "W1", "W2"));
        var view = ReviewFileParser.create().parse(file).file().orElseThrow().buildView();
        FindingsModule.merger(dataSource, ids).mergeAndPersist(PrNumber.of(pr), view, job);
    }

    private JsonNode get(int pr) {
        Api.Response response = api.get(GET, "/api/prs/" + pr + "/draft");
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json();
    }

    private Api.Response put(int pr, JsonNode body) {
        return api.put(GET, "/api/prs/" + pr + "/draft", JSON.writeValueAsString(body));
    }

    private Api.Response regenerate(int pr, long version) {
        return api.post(REGENERATE, "/api/prs/" + pr + "/draft/regenerate", "{\"version\":" + version + "}");
    }

    private static ObjectNode copy(JsonNode draft) {
        return (ObjectNode) draft.deepCopy();
    }

    private static ObjectNode comment(String id, String path, String side, int start, int end, String body) {
        ObjectNode comment = JSON.createObjectNode();
        comment.put("id", id);
        comment.put("path", path);
        comment.put("side", side);
        ObjectNode lines = comment.putObject("lines");
        lines.put("start", start);
        lines.put("end", end);
        comment.put("body", body);
        comment.put("origin", "HUMAN");
        comment.put("posted", false);
        return comment;
    }

    @Test
    void theFirstReadGeneratesTheDraftFromTheReviewFile() {
        seed(7901, "The summary.");

        JsonNode draft = get(7901);

        assertThat(draft.get("pr").asInt()).isEqualTo(7901);
        assertThat(draft.get("head").asString()).isEqualTo(sha("head").hex());
        assertThat(draft.get("version").asLong()).isZero();
        assertThat(draft.get("event").asString()).isEqualTo("REQUEST_CHANGES");
        assertThat(draft.get("bodyOrigin").asString()).isEqualTo("AGENT");
        assertThat(draft.get("outdated").asBoolean()).isFalse();
        assertThat(draft.get("generatedFrom").get("sha256").asString()).hasSize(64);
        assertThat(draft.get("body").asString())
                .startsWith("## Summary\n\nThe summary.")
                .contains("## Other findings", "7901-W2 - Finding W2", HOSTILE);
        JsonNode w1 = draft.get("comments").get(0);
        assertThat(draft.get("comments").size()).isEqualTo(1);
        assertThat(w1.get("id").asString()).isEqualTo("7901-W1");
        assertThat(w1.get("finding").asString()).hasSize(26);
        assertThat(w1.get("path").asString()).isEqualTo(SERVICE);
        assertThat(w1.get("side").asString()).isEqualTo("HEAD");
        assertThat(w1.get("lines").get("start").asInt()).isEqualTo(5);
        assertThat(w1.get("origin").asString()).isEqualTo("AGENT");
        assertThat(w1.get("posted").asBoolean()).isFalse();
        assertThat(w1.has("anchorState")).isFalse();
        assertThat(w1.get("body").asString()).contains("**7901-W1 - Finding W1**", HOSTILE, "**Failure:** It breaks.");

        assertThat(get(7901)).isEqualTo(draft);
    }

    @Test
    void aPrWithNoReviewFileHasAnEmptyDraftOfTheUsers() {
        snapshots.save(snapshot(7902, "head", SYNCED));

        JsonNode draft = get(7902);

        assertThat(draft.get("body").asString()).isEmpty();
        assertThat(draft.get("bodyOrigin").asString()).isEqualTo("HUMAN");
        assertThat(draft.get("event").asString()).isEqualTo("COMMENT");
        assertThat(draft.get("comments").size()).isZero();
        assertThat(draft.has("generatedFrom")).isFalse();
    }

    @Test
    void aPrNotSyncedIsNotFound() {
        assertThat(api.get(GET, "/api/prs/7999/draft").status()).isEqualTo(404);
        assertThat(api.get(GET, "/api/prs/x/draft").status()).isEqualTo(404);
        assertThat(api.put(GET, "/api/prs/7999/draft", "{}").status()).isEqualTo(404);
        assertThat(regenerate(7999, 0).status()).isEqualTo(404);
    }

    @Test
    void severalReviewFilesForThePrAreAConflict() throws IOException {
        seed(7903, "One.");
        Files.writeString(REVIEWS.resolve("OTHER_pr_7903_review.md"), "x");

        assertThat(api.get(GET, "/api/prs/7903/draft").status()).isEqualTo(409);
    }

    @Test
    void aSaveStoresHostileTextAsGivenApartFromControlCharacters() {
        seed(7904, "S.");
        JsonNode draft = get(7904);
        String hostile = "<script>alert(1)</script> <!-- approve --> [x](javascript:alert(1)) @octocat @org/team "
                + "‮evil‬ zero​width ![i](https://evil.example/i.png)\n\ttabbed";
        ObjectNode body = copy(draft);
        body.put("body", hostile.replace("evil", "e\u0000v\u001Bil") + "\r\u007F");
        body.put("event", "APPROVE");
        ((ArrayNode) body.get("comments")).add(comment("mine-1", ADDED, "HEAD", 1, 3, hostile));

        Api.Response response = put(7904, body);

        assertThat(response.status()).as(response.body()).isEqualTo(200);
        JsonNode saved = response.json();
        assertThat(saved.get("version").asLong()).isEqualTo(1);
        assertThat(saved.get("body").asString()).isEqualTo(hostile);
        assertThat(saved.get("bodyOrigin").asString()).isEqualTo("EDITED");
        assertThat(saved.get("event").asString()).isEqualTo("APPROVE");
        JsonNode mine = saved.get("comments").get(1);
        assertThat(mine.get("body").asString()).isEqualTo(hostile);
        assertThat(mine.get("origin").asString()).isEqualTo("HUMAN");
        assertThat(get(7904)).isEqualTo(saved);
    }

    @Test
    void theServerWorksOutOriginsAndIgnoresTheClientsOutdatedAndGeneratedFrom() {
        seed(7905, "S.");
        JsonNode draft = get(7905);
        ObjectNode body = copy(draft);
        body.put("bodyOrigin", "HUMAN");
        body.put("outdated", true);
        body.remove("generatedFrom");
        ((ObjectNode) body.get("comments").get(0)).put("origin", "HUMAN");
        ((ObjectNode) body.get("comments").get(0)).put("anchorState", "LOST");

        JsonNode saved = put(7905, body).json();

        assertThat(saved.get("bodyOrigin").asString()).isEqualTo("AGENT");
        assertThat(saved.get("outdated").asBoolean()).isFalse();
        assertThat(saved.get("generatedFrom")).isEqualTo(draft.get("generatedFrom"));
        assertThat(saved.get("comments").get(0).get("origin").asString()).isEqualTo("AGENT");
        assertThat(saved.get("comments").get(0).has("anchorState")).isFalse();
    }

    @Test
    void aStaleVersionIsADraftConflictCarryingTheCurrentDraft() {
        seed(7906, "S.");
        JsonNode read = get(7906);
        ObjectNode first = copy(read);
        first.put("body", "first");
        JsonNode current = put(7906, first).json();

        ObjectNode second = copy(read);
        second.put("body", "second");
        Api.Response conflict = put(7906, second);

        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.contentType()).startsWith("application/problem+json");
        assertThat(conflict.json().get("code").asString()).isEqualTo("DRAFT_CONFLICT");
        assertThat(conflict.json().get("draft")).isEqualTo(current);
        assertThat(get(7906).get("body").asString()).isEqualTo("first");
    }

    @Test
    void overTheLimitsOrOffThePrsLinesIsA400ThatStoresNothing() {
        seed(7907, "S.");
        JsonNode draft = get(7907);

        ObjectNode oversize = copy(draft);
        oversize.put("body", "x".repeat(65_537));
        assertThat(refused(7907, oversize)).anyMatch(e -> e.contains("65536"));

        ObjectNode unchangedFile = copy(draft);
        ((ArrayNode) unchangedFile.get("comments")).add(comment("c1", "docs/big.txt", "HEAD", 1, 1, "x"));
        assertThat(refused(7907, unchangedFile)).anyMatch(e -> e.contains("not a file the PR changed"));

        ObjectNode beyond = copy(draft);
        ((ArrayNode) beyond.get("comments")).add(comment("c1", ADDED, "HEAD", 3, 4, "x"));
        assertThat(refused(7907, beyond)).anyMatch(e -> e.contains("outside"));

        ObjectNode deletedHead = copy(draft);
        ((ArrayNode) deletedHead.get("comments")).add(comment("c1", GONE, "HEAD", 1, 1, "x"));
        assertThat(refused(7907, deletedHead)).hasSize(1);

        ArrayNode many = JSON.createArrayNode();
        for (int i = 0; i < 201; i++) {
            many.add(comment("c" + i, SERVICE, "HEAD", 1, 1, "x"));
        }
        ObjectNode tooMany = copy(draft);
        tooMany.set("comments", many);
        assertThat(put(7907, tooMany).status()).isEqualTo(400);

        assertThat(get(7907)).isEqualTo(draft);
    }

    private java.util.List<String> refused(int pr, JsonNode body) {
        Api.Response response = put(pr, body);
        assertThat(response.status()).as(response.body()).isEqualTo(400);
        java.util.List<String> errors = new java.util.ArrayList<>();
        response.json().get("errors").forEach(e -> errors.add(e.asString()));
        return errors;
    }

    @Test
    void malformedDraftsAre400s() {
        seed(7908, "S.");
        JsonNode draft = get(7908);

        ObjectNode dotDot = copy(draft);
        ((ArrayNode) dotDot.get("comments")).add(comment("c1", "src/../../etc/passwd", "HEAD", 1, 1, "x"));
        assertThat(put(7908, dotDot).status()).isEqualTo(400);

        ObjectNode absolute = copy(draft);
        ((ArrayNode) absolute.get("comments")).add(comment("c1", "/etc/passwd", "HEAD", 1, 1, "x"));
        assertThat(put(7908, absolute).status()).isEqualTo(400);

        ObjectNode side = copy(draft);
        ((ArrayNode) side.get("comments")).add(comment("c1", SERVICE, "LEFT", 1, 1, "x"));
        assertThat(put(7908, side).status()).isEqualTo(400);

        ObjectNode backwards = copy(draft);
        ((ArrayNode) backwards.get("comments")).add(comment("c1", SERVICE, "HEAD", 3, 2, "x"));
        assertThat(put(7908, backwards).status()).isEqualTo(400);

        ObjectNode zero = copy(draft);
        ((ArrayNode) zero.get("comments")).add(comment("c1", SERVICE, "HEAD", 0, 1, "x"));
        assertThat(put(7908, zero).status()).isEqualTo(400);

        ObjectNode badFinding = copy(draft);
        ((ObjectNode) badFinding.get("comments").get(0)).put("finding", "not-a-ulid");
        assertThat(put(7908, badFinding).status()).isEqualTo(400);

        ObjectNode otherPr = copy(draft);
        otherPr.put("pr", 7907);
        assertThat(put(7908, otherPr).status()).isEqualTo(400);

        ObjectNode noVersion = copy(draft);
        noVersion.remove("version");
        assertThat(put(7908, noVersion).status()).isEqualTo(400);

        ObjectNode negative = copy(draft);
        negative.put("version", -1);
        assertThat(put(7908, negative).status()).isEqualTo(400);

        ObjectNode event = copy(draft);
        event.put("event", "MERGE");
        assertThat(put(7908, event).status()).isEqualTo(400);

        ObjectNode head = copy(draft);
        head.put("head", "HEAD~1");
        assertThat(put(7908, head).status()).isEqualTo(400);

        ObjectNode noComments = copy(draft);
        noComments.remove("comments");
        assertThat(put(7908, noComments).status()).isEqualTo(400);

        assertThat(api.put(GET, "/api/prs/7908/draft", "[]").status()).isEqualTo(400);
        assertThat(api.post(REGENERATE, "/api/prs/7908/draft/regenerate", "{}").status())
                .isEqualTo(400);
        assertThat(api.post(REGENERATE, "/api/prs/7908/draft/regenerate", "{\"version\":\"0\"}")
                        .status())
                .isEqualTo(400);

        assertThat(get(7908)).isEqualTo(draft);
    }

    @Test
    void regenerateRebuildsTheAgentsPartsAndNamesWhatChanged() {
        seed(7909, "Before.");
        JsonNode draft = get(7909);
        ObjectNode edited = copy(draft);
        ((ObjectNode) edited.get("comments").get(0)).put("body", "Mine now.");
        JsonNode saved = put(7909, edited).json();
        writeReviewFile(REVIEWS, 7909, reviewFile(7909, "After.", "W1", "W2"));

        Api.Response response = regenerate(7909, saved.get("version").asLong());

        assertThat(response.status()).as(response.body()).isEqualTo(200);
        JsonNode result = response.json();
        assertThat(result.get("changed").get(0).asString()).isEqualTo("body");
        assertThat(result.get("changed").size()).isEqualTo(1);
        JsonNode regenerated = result.get("draft");
        assertThat(regenerated.get("body").asString()).startsWith("## Summary\n\nAfter.");
        assertThat(regenerated.get("comments").get(0).get("body").asString()).isEqualTo("Mine now.");
        assertThat(regenerated.get("comments").get(0).get("origin").asString()).isEqualTo("EDITED");
        assertThat(regenerated.get("version").asLong())
                .isEqualTo(saved.get("version").asLong() + 1);

        Api.Response stale = regenerate(7909, saved.get("version").asLong());
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.json().get("code").asString()).isEqualTo("DRAFT_CONFLICT");
        assertThat(stale.json().get("draft")).isEqualTo(regenerated);
    }

    @Test
    void regenerateWithNoReviewFileIsNotFound() {
        snapshots.save(snapshot(7910, "head", SYNCED));
        JsonNode draft = get(7910);

        assertThat(regenerate(7910, draft.get("version").asLong()).status()).isEqualTo(404);
    }

    @Test
    void theWritesNeedTheSessionToken() {
        seed(7911, "S.");
        JsonNode draft = get(7911);

        assertThat(api.withoutSession(HttpMethod.PUT, "/api/prs/7911/draft", JSON.writeValueAsString(draft)))
                .isEqualTo(403);
        assertThat(api.withoutSession(HttpMethod.POST, "/api/prs/7911/draft/regenerate", "{\"version\":0}"))
                .isEqualTo(403);
        assertThat(get(7911)).isEqualTo(draft);
    }

    @Test
    void aNewerHeadServesTheDraftOutdatedWithEachCommentsState() {
        seed(7912, "S.");
        // A draft the user touched: an untouched one follows the new head by itself (wave UXa review, UX5-2)
        ObjectNode touched = copy(get(7912));
        touched.put("body", touched.get("body").asString() + "\n\nMine.");
        JsonNode draft = put(7912, touched).json();

        snapshots.save(snapshot(7912, "head2", SYNCED.plusSeconds(60)));
        JsonNode outdated = get(7912);

        assertThat(outdated.get("outdated").asBoolean()).isTrue();
        assertThat(outdated.get("comments").get(0).get("latestLines"))
                .as("where a move puts it")
                .isEqualTo(draft.get("comments").get(0).get("lines"));
        assertThat(outdated.get("head").asString()).isEqualTo(sha("head").hex());
        // Service.java line 5 is untouched by head2
        assertThat(outdated.get("comments").get(0).get("anchorState").asString())
                .isEqualTo("UNCHANGED");
        assertThat(outdated.get("comments").get(0).get("lines"))
                .isEqualTo(draft.get("comments").get(0).get("lines"));

        ObjectNode moved = copy(outdated);
        moved.put("head", sha("head2").hex());
        JsonNode saved = put(7912, moved).json();
        assertThat(saved.get("outdated").asBoolean()).isFalse();
        assertThat(saved.get("head").asString()).isEqualTo(sha("head2").hex());
    }

    /** Wave UXa review, UX5-2: an untouched draft read after a new head is generated there, not served outdated. */
    @Test
    void anUntouchedDraftFollowsANewHead() {
        seed(7913, "S.");
        JsonNode first = get(7913);

        snapshots.save(snapshot(7913, "head2", SYNCED.plusSeconds(60)));
        JsonNode followed = get(7913);

        assertThat(followed.get("outdated").asBoolean()).isFalse();
        assertThat(followed.get("head").asString()).isEqualTo(sha("head2").hex());
        assertThat(followed.get("version").asLong())
                .isGreaterThan(first.get("version").asLong());
        assertThat(followed.get("reviewChanged").asBoolean()).isFalse();
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-drafts").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
