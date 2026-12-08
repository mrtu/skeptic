package dev.joao.skeptic.app.api.findings;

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
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshots;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.stream.StreamSupport;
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

/**
 * {@code /findings}, {@code /hints} and {@code /review-file}, and the edits and export that wait for FIN-3. Review
 * text is untrusted: it must come back as JSON strings, byte for byte.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(WorkspaceFixture.Beans.class)
class FindingsApiTest {

    private static final Instant SYNCED = Instant.parse("2026-12-01T10:00:00Z");
    private static final Path REVIEWS = tempDir();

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

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
    }

    @Test
    void findingsCarryAnchorsStatusAndTheirBlockFromTheReviewFile() {
        snapshots.save(snapshot(7601, "head", SYNCED));
        JobId job = JobId.of(ids.next());
        WorkspaceFixture.submit(sink, job, 7601, "head", "W1", SERVICE, Side.HEAD, 5);
        WorkspaceFixture.submit(sink, job, 7601, "head", "B1", GONE, Side.BASE, 2);
        writeReviewFile(REVIEWS, 7601, reviewFile(7601, "Clean.", "W1"));

        JsonNode findings =
                api.get("/api/prs/{n}/findings", "/api/prs/7601/findings").json();
        assertThat(findings.size()).isEqualTo(2);
        JsonNode blocker = findings.get(0);
        assertThat(blocker.get("fileId").asString()).as("by severity").isEqualTo("7601-B1");
        assertThat(blocker.get("status").asString()).isEqualTo("DRAFT");
        assertThat(blocker.get("origin").asString()).isEqualTo("SUBMISSION");
        assertThat(blocker.get("introduced").asString()).isEqualTo("INTRODUCED");
        assertThat(blocker.has("body")).as("not in the review file").isFalse();
        assertThat(blocker.get("pendingEdits").size()).isZero();
        JsonNode anchor = blocker.get("anchors").get(0);
        assertThat(anchor.get("commit").asString()).isEqualTo(sha("base").hex());
        assertThat(anchor.get("path").asString()).isEqualTo(GONE);
        assertThat(anchor.get("side").asString()).isEqualTo("BASE");
        assertThat(anchor.get("lines").get("start").asInt()).isEqualTo(2);
        assertThat(anchor.get("role").asString()).isEqualTo("PRIMARY");

        JsonNode warning = findings.get(1);
        assertThat(warning.get("title").asString()).isEqualTo("Finding W1 " + HOSTILE);
        assertThat(warning.get("body").asString())
                .startsWith("- **Where:** `" + SERVICE + ":5`")
                .contains("- **What:** " + HOSTILE)
                .doesNotContain("##### 7601-W1");
        assertThat(warning.get("anchors").get(0).get("commit").asString())
                .isEqualTo(sha("head").hex());
    }

    @Test
    void findingsOfAPrWithoutAReviewFileHaveNoBody() {
        snapshots.save(snapshot(7602, "head", SYNCED));
        WorkspaceFixture.submit(sink, JobId.of(ids.next()), 7602, "head", "S1", SERVICE, Side.HEAD, 21);

        JsonNode findings =
                api.get("/api/prs/{n}/findings", "/api/prs/7602/findings").json();
        assertThat(findings.get(0).has("body")).isFalse();
        assertThat(api.get("/api/prs/{n}/findings", "/api/prs/7699/findings").status())
                .isEqualTo(404);
        assertThat(api.get("/api/prs/{n}/findings", "/api/prs/x/findings").status())
                .isEqualTo(404);
    }

    @Test
    void hintsAreEmptyUntilTheFindingsModuleCanQueryThem() {
        snapshots.save(snapshot(7603, "head", SYNCED));

        assertThat(api.get("/api/prs/{n}/hints", "/api/prs/7603/hints").json().size())
                .isZero();
        assertThat(api.get("/api/prs/{n}/hints", "/api/prs/7699/hints").status())
                .isEqualTo(404);
    }

    @Test
    void aLintCleanReviewFileIsWritable() {
        snapshots.save(snapshot(7604, "head", SYNCED));
        String text = reviewFile(7604, "Clean " + HOSTILE, "W1");
        writeReviewFile(REVIEWS, 7604, text);

        Api.Response response = api.get("/api/prs/{n}/review-file", "/api/prs/7604/review-file");
        JsonNode file = response.json();
        assertThat(file.get("raw").asString()).isEqualTo(text);
        assertThat(file.get("path").asString()).endsWith("NO-ISSUE_pr_7604_review.md");
        assertThat(file.get("metadata").get("pr").asInt()).isEqualTo(7604);
        assertThat(file.get("metadata").get("reviewedAt").asString()).isEqualTo("2026-12-01");
        assertThat(file.get("metadata").get("verdict").asString()).isEqualTo("Request Changes");
        assertThat(file.get("readOnly").asBoolean()).isFalse();
        assertThat(file.get("lint").get("status").asString()).isEqualTo("PASSED");
    }

    @Test
    void aLintFailingReviewFileIsReadOnlyWithItsErrors() {
        snapshots.save(snapshot(7605, "head", SYNCED));
        writeReviewFile(REVIEWS, 7605, reviewFile(7605, "LINT-FAIL", "W1"));

        JsonNode file =
                api.get("/api/prs/{n}/review-file", "/api/prs/7605/review-file").json();
        assertThat(file.get("readOnly").asBoolean()).isTrue();
        assertThat(file.get("lint").get("status").asString()).isEqualTo("FAILED");
        assertThat(file.get("lint").get("errors").get(0).asString()).isEqualTo("R022 line 3: " + HOSTILE);
    }

    @Test
    void aLinterThatCannotRunLeavesTheFileWritable() {
        snapshots.save(snapshot(7606, "head", SYNCED));
        writeReviewFile(REVIEWS, 7606, reviewFile(7606, "LINT-UNAVAILABLE", "W1"));

        JsonNode file =
                api.get("/api/prs/{n}/review-file", "/api/prs/7606/review-file").json();
        assertThat(file.get("readOnly").asBoolean()).isFalse();
        assertThat(file.get("lint").get("status").asString()).isEqualTo("UNAVAILABLE");
    }

    @Test
    void missingAmbiguousAndLinkedReviewFilesAreProblems() throws IOException {
        snapshots.save(snapshot(7607, "head", SYNCED));
        assertThat(api.get("/api/prs/{n}/review-file", "/api/prs/7607/review-file")
                        .status())
                .isEqualTo(404);

        writeReviewFile(REVIEWS, 7607, reviewFile(7607, "One", "W1"));
        Files.writeString(REVIEWS.resolve("ENG-1_pr_7607_review.md"), "two");
        assertThat(api.get("/api/prs/{n}/review-file", "/api/prs/7607/review-file")
                        .status())
                .isEqualTo(409);

        snapshots.save(snapshot(7608, "head", SYNCED));
        Path outside = Files.writeString(Files.createTempFile("skeptic-outside", ".md"), "secret");
        Files.createSymbolicLink(REVIEWS.resolve("NO-ISSUE_pr_7608_review.md"), outside);
        Api.Response linked = api.get("/api/prs/{n}/review-file", "/api/prs/7608/review-file");
        assertThat(linked.status()).isEqualTo(409);
        assertThat(linked.body()).doesNotContain("secret");
        // and the findings still list, without bodies
        assertThat(api.get("/api/prs/{n}/findings", "/api/prs/7608/findings").status())
                .isEqualTo(200);
    }

    @Test
    void writesNeedTheSessionToken() {
        snapshots.save(snapshot(7610, "head", SYNCED));
        for (var write : List.of(
                List.of(HttpMethod.POST.name(), "/api/prs/7610/export"),
                List.of(HttpMethod.POST.name(), "/api/prs/7610/findings"),
                List.of(HttpMethod.POST.name(), "/api/edits/01ARZ3NDEKTSV4RRFFQ69G5FAV/undo"),
                List.of(HttpMethod.PATCH.name(), "/api/findings/01ARZ3NDEKTSV4RRFFQ69G5FAV"))) {
            assertThat(api.withoutSession(HttpMethod.valueOf(write.get(0)), write.get(1), "{}"))
                    .as(write.toString())
                    .isEqualTo(403);
        }
    }

    @Test
    void threadsOnLinesComeFromTheSnapshotAtTheHead() {
        snapshots.save(snapshot(7611, "head", SYNCED));

        JsonNode threads =
                api.get("/api/prs/{n}/threads", "/api/prs/7611/threads").json();
        List<String> ids = StreamSupport.stream(threads.spliterator(), false)
                .map(t -> t.get("id").asString())
                .toList();
        assertThat(ids).as("the thread on the whole PR has no line").containsExactly("thread-1");
        JsonNode thread = threads.get(0);
        assertThat(thread.get("path").asString()).isEqualTo(SERVICE);
        assertThat(thread.get("line").asInt()).isEqualTo(21);
        assertThat(thread.get("resolved").asBoolean()).isFalse();
        assertThat(thread.get("comments").get(0).get("body").asString()).isEqualTo(HOSTILE);
        assertThat(api.get(
                                "/api/prs/{n}/threads",
                                "/api/prs/7611/threads?head=" + sha("head").hex())
                        .json()
                        .size())
                .isEqualTo(1);
        assertThat(api.get(
                                "/api/prs/{n}/threads",
                                "/api/prs/7611/threads?head=" + sha("head2").hex())
                        .status())
                .isEqualTo(404);
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-reviews").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
