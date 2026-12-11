package dev.joao.skeptic.app.api.findings;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.stream.StreamSupport;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * The history on real data (wave THR review, T7-2): a pending edit changes no stored field, so an edit event's
 * {@code before} and {@code after} are equal, and the event serves the edit it names with its kind and payload, in the
 * finding's events and in the PR's activity. Every response is checked against the contract.
 */
@SpringBootTest(properties = dev.joao.skeptic.app.api.jobs.GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, AskStubs.class})
class HistoryApiTest {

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
    UlidGenerator ids;

    @Autowired
    DataSource dataSource;

    private Api api() {
        return new Api(mvc);
    }

    @Test
    void anEditEventSaysWhatTheEditDidWhereItsSnapshotsCannot() {
        seed(8201);
        String key = key(8201, "8201-W1");

        Api.Response edited = api().patch("/api/findings/{key}", "/api/findings/" + key, "{\"severity\":\"NIT\"}");
        assertThat(edited.status()).as(edited.body()).isEqualTo(200);
        String edit = edited.json().get("pendingEdits").get(0).get("id").asString();

        JsonNode made = events(key).get(0);
        assertThat(made.get("operation").asString()).isEqualTo("EDIT_MADE");
        // The store did not change: only the edit says what happened
        assertThat(made.get("before")).isEqualTo(made.get("after"));
        assertThat(made.get("refs").get("edit").asString()).isEqualTo(edit);
        JsonNode served = made.get("edit");
        assertThat(served.get("id").asString()).isEqualTo(edit);
        assertThat(served.get("kind").asString()).isEqualTo("severity");
        assertThat(served.get("payload").get("from").asString()).isEqualTo("WARNING");
        assertThat(served.get("payload").get("severity").asString()).isEqualTo("NIT");
        assertThat(served.get("origin").asString()).isEqualTo("USER");
        assertThat(made.get("revertible").asBoolean()).isTrue();

        // Undone, the edit is still named, and the activity serves the same
        Api.Response undone = api().post("/api/edits/{id}/undo", "/api/edits/" + edit + "/undo", null);
        assertThat(undone.status()).as(undone.body()).isEqualTo(200);
        JsonNode undo = events(key).get(0);
        assertThat(undo.get("operation").asString()).isEqualTo("EDIT_UNDONE");
        assertThat(undo.get("edit").get("kind").asString()).isEqualTo("severity");
        assertThat(undo.get("revertible").asBoolean()).isTrue();

        JsonNode activity = api().get("/api/prs/{n}/activity", "/api/prs/8201/activity?operation=EDIT_MADE")
                .json()
                .get("items");
        assertThat(activity)
                .singleElement()
                .satisfies(item -> assertThat(item.get("event")
                                .get("edit")
                                .get("payload")
                                .get("severity")
                                .asString())
                        .isEqualTo("NIT"));
    }

    @Test
    void anEventWithoutAnEditNamesNoneAndAMessageIsNotRevertible() {
        seed(8202);
        String key = key(8202, "8202-W1");
        Api.Response posted = api().post(
                        "/api/findings/{key}/thread/messages",
                        "/api/findings/" + key + "/thread/messages",
                        "{\"text\":\"A note\",\"ask\":false}");
        assertThat(posted.status()).as(posted.body()).isEqualTo(202);

        JsonNode message = events(key).get(0);
        assertThat(message.get("operation").asString()).isEqualTo("MESSAGE_POSTED");
        assertThat(message.has("edit")).isFalse();
        assertThat(message.get("revertible").asBoolean()).isFalse();
    }

    private JsonNode events(String key) {
        Api.Response response = api().get("/api/findings/{key}/events", "/api/findings/" + key + "/events");
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return response.json();
    }

    private void seed(int pr) {
        snapshots.save(snapshot(pr, "head", SYNCED));
        try {
            String text = Files.readString(FIXTURE).replace("301", String.valueOf(pr));
            Path file = WorkspaceFixture.writeReviewFile(REVIEWS, pr, text);
            var view =
                    ReviewFileParser.create().parse(file).file().orElseThrow().buildView();
            FindingsModule.merger(dataSource, ids).mergeAndPersist(PrNumber.of(pr), view, JobId.of(ids.next()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String key(int pr, String fileId) {
        JsonNode all = api().get("/api/prs/{n}/findings", "/api/prs/" + pr + "/findings")
                .json();
        return StreamSupport.stream(all.spliterator(), false)
                .filter(f -> f.path("fileId").asString("").equals(fileId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + fileId))
                .get("key")
                .asString();
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-history-api").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
