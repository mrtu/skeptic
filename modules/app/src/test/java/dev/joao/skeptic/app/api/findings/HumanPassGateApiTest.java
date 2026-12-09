package dev.joao.skeptic.app.api.findings;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.StreamSupport;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * W-1: while the linter does not accept a human pass, edits, adds and exports are refused with
 * {@code HUMAN_PASS_UNSUPPORTED} and {@code /api/meta} says why. Undo stays open, so pending edits can be cleared.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, HumanPassGateApiTest.Gate.class})
class HumanPassGateApiTest {

    private static final int PR = 7961;
    private static final Path REVIEWS = tempDir();
    private static final Path FIXTURE = Path.of("../../fixtures/findings/NO-ISSUE_pr_301_review.md");
    private static final AtomicReference<Optional<String>> REFUSAL = new AtomicReference<>(Optional.empty());
    private static final AtomicBoolean PROBING = new AtomicBoolean();

    @TestConfiguration(proxyBeanMethods = false)
    static class Gate {
        @Bean
        @Primary
        HumanPassGate testHumanPassGate() {
            return new HumanPassGate() {
                @Override
                public Optional<String> refusal() {
                    return REFUSAL.get();
                }

                @Override
                public State state() {
                    return new State(REFUSAL.get(), PROBING.get());
                }
            };
        }
    }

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
    PendingEdits edits;

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
    }

    @AfterEach
    void reopen() {
        REFUSAL.set(Optional.empty());
        PROBING.set(false);
    }

    /** F17-1: while the linter is being probed, meta says so, so the UI asks again rather than keep edits off. */
    @Test
    void metaSaysWhileTheLinterIsBeingProbed() {
        REFUSAL.set(Optional.of("The linter could not be checked for a human pass, so edits are off: being probed"));
        PROBING.set(true);
        JsonNode probing = api.get("/api/meta", "/api/meta").json();
        assertThat(probing.get("editsProbing").asBoolean()).isTrue();
        assertThat(probing.get("editsBlocked").asString()).contains("being probed");

        REFUSAL.set(Optional.of(HumanPassGate.UNSUPPORTED));
        PROBING.set(false);
        JsonNode rejected = api.get("/api/meta", "/api/meta").json();
        assertThat(rejected.has("editsProbing")).isFalse();
        assertThat(rejected.get("editsBlocked").asString()).isEqualTo(HumanPassGate.UNSUPPORTED);
    }

    @Test
    void aLinterThatRefusesAHumanPassClosesEditsAndExportButNotUndo() throws IOException {
        seed();
        String w2 = key("7961-W2");
        EditOutcome before = edits.changeSeverity(FindingKey.of(w2), Severity.NIT, EditsController.BY);
        String pending = ((EditOutcome.Recorded) before).edit().id().value();
        REFUSAL.set(Optional.of(HumanPassGate.UNSUPPORTED));

        JsonNode meta = api.get("/api/meta", "/api/meta").json();
        assertThat(meta.get("editsBlocked").asString()).isEqualTo(HumanPassGate.UNSUPPORTED);

        refused(api.patch("/api/findings/{key}", "/api/findings/" + w2, "{\"severity\":\"BLOCKER\"}"));
        refused(api.post(
                "/api/prs/{n}/findings",
                "/api/prs/" + PR + "/findings",
                "{\"severity\":\"NIT\",\"title\":\"t\",\"where\":\"w\",\"what\":\"x\",\"rule\":\"r\","
                        + "\"anchor\":{\"path\":\"" + SERVICE
                        + "\",\"side\":\"HEAD\",\"lines\":{\"start\":1,\"end\":1}}}"));
        refused(api.post("/api/prs/{n}/export", "/api/prs/" + PR + "/export", null));

        Api.Response undone = api.post("/api/edits/{id}/undo", "/api/edits/" + pending + "/undo", null);
        assertThat(undone.status()).as(undone.body()).isEqualTo(200);

        // Once the linter takes a human pass, everything is open again
        REFUSAL.set(Optional.empty());
        assertThat(api.get("/api/meta", "/api/meta").json().has("editsBlocked")).isFalse();
        assertThat(api.patch("/api/findings/{key}", "/api/findings/" + w2, "{\"severity\":\"BLOCKER\"}")
                        .status())
                .isEqualTo(200);
    }

    private static void refused(Api.Response response) {
        assertThat(response.status()).as(response.body()).isEqualTo(409);
        assertThat(response.json().get("code").asString()).isEqualTo("HUMAN_PASS_UNSUPPORTED");
        assertThat(response.json().get("detail").asString()).isEqualTo(HumanPassGate.UNSUPPORTED);
    }

    private void seed() throws IOException {
        snapshots.save(snapshot(PR, "head", Instant.parse("2026-12-01T10:00:00Z")));
        String text = Files.readString(FIXTURE).replace("301", String.valueOf(PR));
        Path file = WorkspaceFixture.writeReviewFile(REVIEWS, PR, text);
        var view = ReviewFileParser.create().parse(file).file().orElseThrow().buildView();
        FindingsModule.merger(dataSource, ids).mergeAndPersist(PrNumber.of(PR), view, JobId.of(ids.next()));
    }

    private String key(String fileId) {
        JsonNode findings =
                api.get("/api/prs/{n}/findings", "/api/prs/" + PR + "/findings").json();
        return StreamSupport.stream(findings.spliterator(), false)
                .filter(f -> f.path("fileId").asString("").equals(fileId))
                .findFirst()
                .orElseThrow()
                .get("key")
                .asString();
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-gate").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
