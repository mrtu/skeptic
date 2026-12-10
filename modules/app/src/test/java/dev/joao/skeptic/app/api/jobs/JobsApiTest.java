package dev.joao.skeptic.app.api.jobs;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.stream.StreamSupport;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * {@code /api/jobs}: enqueue with deduplication, list filters, detail with stages, cancel and resume, and errors.
 * Every response is validated against {@code contracts/openapi.yaml} by {@link Api}. Each test uses its own PR
 * numbers, because the context and its database are shared.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(GateHandlerConfig.class)
class JobsApiTest {

    private static final String UNKNOWN_ID = "01ARZ3NDEKTSV4RRFFQ69G5FAV";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    GateHandler gates;

    @Autowired
    JobQueue queue;

    @Autowired
    SkepticProperties skeptic;

    @Autowired
    DataSource dataSource;

    @Autowired
    JobEventStream events;

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        awaitIdle();
    }

    @AfterEach
    void openGates() {
        gates.openAll();
        awaitIdle();
        gates.closeNewGates();
    }

    @Test
    void enqueueIsDeduplicatedOnTypePrHeadAndParams() {
        Api.Response first = api.post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":1001}");
        assertThat(first.status()).isEqualTo(202);
        String id = first.json().get("id").asString();
        assertThat(first.json().get("type").asString()).isEqualTo("SYNC");
        assertThat(first.json().get("pr").asInt()).isEqualTo(1001);
        assertThat(first.json().get("priority").asString()).isEqualTo("user");
        assertThat(first.json().has("head")).as("no head was given").isFalse();

        Api.Response again = api.post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":1001}");
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.json().get("id").asString()).isEqualTo(id);

        // The defaults written out, in another key order, are the same params
        Api.Response explicit = api.post(
                "/api/jobs",
                "/api/jobs",
                "{\"params\":{\"stackParents\":[],\"baseRef\":\"master\"},\"pr\":1001,\"type\":\"SYNC\"}");
        assertThat(explicit.status()).isEqualTo(200);
        assertThat(explicit.json().get("id").asString()).isEqualTo(id);

        Api.Response otherParams =
                api.post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":1001,\"params\":{\"baseRef\":\"main\"}}");
        assertThat(otherParams.status()).isEqualTo(202);
        assertThat(otherParams.json().get("id").asString()).isNotEqualTo(id);

        Api.Response otherHead = api.post(
                "/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":1001,\"head\":\"" + "a".repeat(40) + "\"}");
        assertThat(otherHead.status()).isEqualTo(202);
        assertThat(otherHead.json().get("head").asString()).isEqualTo("a".repeat(40));

        Api.Response otherPr = api.post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":1002}");
        assertThat(otherPr.status()).isEqualTo(202);

        // A finished job is not a duplicate
        gates.open(1001);
        await("job " + id + " to succeed", () -> status(id) == JobStatus.SUCCEEDED);
        Api.Response afterwards = api.post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":1001}");
        assertThat(afterwards.status()).isEqualTo(202);
        assertThat(afterwards.json().get("id").asString()).isNotEqualTo(id);
    }

    @Test
    void listFiltersByPrAndStatusNewestFirstWithALimit() {
        String a = enqueue(1101);
        String b = enqueue(1102);
        gates.open(1101);
        await("job a to succeed", () -> status(a) == JobStatus.SUCCEEDED);
        // Two deterministic workers (DESIGN §5.3): keep c from finishing while the test lists
        gates.reclose(1101);
        String c = enqueue(1101);

        Api.Response forPr = api.get("/api/jobs", "/api/jobs?pr=1101");
        assertThat(ids(forPr.json())).containsExactly(c, a);

        Api.Response succeeded = api.get("/api/jobs", "/api/jobs?pr=1101&status=SUCCEEDED");
        assertThat(ids(succeeded.json())).containsExactly(a);

        Api.Response all = api.get("/api/jobs", "/api/jobs");
        List<String> allIds = ids(all.json());
        assertThat(allIds).contains(a, b, c);
        assertThat(allIds.indexOf(c)).isLessThan(allIds.indexOf(b));
        assertThat(allIds.indexOf(b)).isLessThan(allIds.indexOf(a));
        List<Instant> created = StreamSupport.stream(all.json().spliterator(), false)
                .map(j -> Instant.parse(j.get("createdAt").asString()))
                .toList();
        assertThat(created).isSortedAccordingTo((x, y) -> y.compareTo(x));

        Api.Response limited = api.get("/api/jobs", "/api/jobs?limit=1");
        assertThat(ids(limited.json())).containsExactly(allIds.getFirst());
    }

    @Test
    void listRejectsBadFiltersAsProblems() {
        for (String query : List.of("status=NOPE", "limit=0", "limit=501", "pr=0", "pr=abc", "limit=x")) {
            Api.Response response = api.get("/api/jobs", "/api/jobs?" + query);
            assertThat(response.status()).as(query).isEqualTo(400);
            assertThat(response.contentType()).as(query).startsWith("application/problem+json");
            assertThat(response.json().get("status").asInt()).as(query).isEqualTo(400);
        }
        assertThat(api.get("/api/jobs", "/api/jobs?limit=500").status()).isEqualTo(200);
    }

    @Test
    void detailShowsParamsStagesAndRecentEvents() {
        String id = enqueue(1201);
        await("the handler to wait at its gate", () -> types(id).contains("gate-waiting"));

        JsonNode running = api.get("/api/jobs/{id}", "/api/jobs/" + id).json();
        assertThat(running.get("status").asString()).isEqualTo("RUNNING");
        assertThat(running.get("params").get("pr").asInt()).isEqualTo(1201);
        assertThat(running.get("params").get("baseRef").asString()).isEqualTo("master");
        assertThat(stages(running)).containsExactly("first=succeeded", "second=running", "third=pending");
        assertThat(eventTypes(running)).containsExactly("queued", "started", "gate-waiting");
        assertThat(running.get("recentEvents").get(0).get("sequence").asLong()).isEqualTo(1);

        gates.open(1201);
        // The queue records the status before it emits the final event, so wait for both
        await(
                "job to succeed",
                () -> status(id) == JobStatus.SUCCEEDED && types(id).contains("succeeded"));
        JsonNode done = api.get("/api/jobs/{id}", "/api/jobs/" + id).json();
        assertThat(stages(done)).containsExactly("first=succeeded", "second=succeeded", "third=skipped");
        assertThat(eventTypes(done)).containsExactly("queued", "started", "gate-waiting", "succeeded");
        assertThat(done.has("finishedAt")).isTrue();
    }

    @Test
    void theReplayLogsOfAJobRunAreServedAsText() throws IOException {
        String id = enqueue(1261);
        Api.Response empty = api.get("/api/jobs/{id}/replay-misses", "/api/jobs/" + id + "/replay-misses");
        assertThat(empty.status()).isEqualTo(200);
        assertThat(empty.json().get("misses").size()).isZero();
        assertThat(empty.json().get("repeats").size()).isZero();

        Path tmp = Files.createDirectories(
                skeptic.runRoot().toAbsolutePath().normalize().resolve(id).resolve("work/tmp"));
        Files.writeString(
                tmp.resolve("replay-misses.jsonl"),
                "{\"cli\":\"gh\",\"argv\":[\"<script>x</script>\"],\"key\":\"k\"}\n");
        Files.writeString(
                tmp.resolve("replay-repeats.jsonl"),
                "{\"cli\":\"gh\",\"argv\":[\"api\"],\"key\":\"k\",\"call\":2,\"replayedDupIndex\":1}\n");
        JsonNode logs = api.get("/api/jobs/{id}/replay-misses", "/api/jobs/" + id + "/replay-misses")
                .json();
        assertThat(logs.get("misses").get(0).get("argv").get(0).asString()).isEqualTo("<script>x</script>");
        assertThat(logs.get("repeats").get(0).get("call").asInt()).isEqualTo(2);
        assertThat(logs.get("repeats").get(0).get("replayed").asInt()).isEqualTo(1);
        assertThat(logs.get("truncated").asBoolean()).isFalse();

        for (String unknown : List.of(UNKNOWN_ID, "not-a-ulid")) {
            assertThat(api.get("/api/jobs/{id}/replay-misses", "/api/jobs/" + unknown + "/replay-misses")
                            .status())
                    .isEqualTo(404);
        }
        gates.open(1261);
    }

    @Test
    void failedJobCarriesItsError() {
        String id = enqueue(1251);
        gates.failOnOpen(1251);
        gates.open(1251);
        await("job to fail", () -> status(id) == JobStatus.FAILED);

        JsonNode failed = api.get("/api/jobs/{id}", "/api/jobs/" + id).json();
        assertThat(failed.get("error").asString()).isEqualTo("gate 1251 failed");
        assertThat(stages(failed)).containsExactly("first=succeeded", "second=skipped", "third=skipped");
    }

    @Test
    void cancellingAQueuedJobKeepsItFromRunning() {
        // Two jobs ahead of it hold the deterministic workers (at most two), so the third waits in the queue
        String first = enqueue(1301);
        String second = enqueue(1302);
        String queued = enqueue(1303);
        await("the first job to run", () -> gates.started(1301));
        assertThat(status(queued)).isEqualTo(JobStatus.QUEUED);

        Api.Response cancelled = api.post("/api/jobs/{id}/cancel", "/api/jobs/" + queued + "/cancel", null);
        assertThat(cancelled.status()).isEqualTo(202);
        assertThat(cancelled.json().get("status").asString()).isEqualTo("CANCELLED");

        gates.open(1301);
        gates.open(1302);
        gates.open(1303);
        await(
                "the busy jobs to finish",
                () -> status(first).isTerminal() && status(second).isTerminal());
        awaitIdle();
        assertThat(status(queued)).isEqualTo(JobStatus.CANCELLED);
        assertThat(gates.started(1303)).as("the cancelled job never ran").isFalse();

        Api.Response again = api.post("/api/jobs/{id}/cancel", "/api/jobs/" + queued + "/cancel", null);
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.json().get("detail").asString()).contains("CANCELLED");
    }

    @Test
    void cancellingARunningJobStopsItAndItStaysCancelled() {
        String id = enqueue(1401);
        await("the job to run", () -> gates.started(1401));

        Api.Response cancelled = api.post("/api/jobs/{id}/cancel", "/api/jobs/" + id + "/cancel", null);
        assertThat(cancelled.status()).isEqualTo(202);
        assertThat(cancelled.json().get("status").asString()).isEqualTo("CANCELLED");

        await("the handler to see the cancellation", () -> gates.sawCancel(1401));
        // The handler returned normally. The queue must not turn that into SUCCEEDED.
        Instant until = Instant.now().plus(Duration.ofMillis(500));
        while (Instant.now().isBefore(until)) {
            assertThat(status(id)).isEqualTo(JobStatus.CANCELLED);
        }
        JsonNode detail = api.get("/api/jobs/{id}", "/api/jobs/" + id).json();
        assertThat(detail.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(eventTypes(detail)).contains("cancelled").doesNotContain("succeeded");
    }

    @Test
    void unknownJobsAreNotFoundProblems() {
        for (String id : List.of(UNKNOWN_ID, "not-a-ulid")) {
            Api.Response get = api.get("/api/jobs/{id}", "/api/jobs/" + id);
            assertThat(get.status()).isEqualTo(404);
            assertThat(get.contentType()).startsWith("application/problem+json");
            assertThat(api.post("/api/jobs/{id}/cancel", "/api/jobs/" + id + "/cancel", null)
                            .status())
                    .isEqualTo(404);
            assertThat(api.post("/api/jobs/{id}/resume", "/api/jobs/" + id + "/resume", null)
                            .status())
                    .isEqualTo(404);
        }
    }

    @Test
    void onlyAiJobsWithAHandlerResume() {
        String sync = enqueue(1501);
        Api.Response deterministic = api.post("/api/jobs/{id}/resume", "/api/jobs/" + sync + "/resume", null);
        assertThat(deterministic.status()).isEqualTo(409);
        assertThat(deterministic.json().get("detail").asString()).contains("only AI jobs");

        // No REVIEW handler until WF-2, so the API won't enqueue one. The queue itself still can.
        Job review = queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(1501), "b".repeat(40), "{}", JobPriority.USER));
        Api.Response ai = api.post("/api/jobs/{id}/resume", "/api/jobs/" + review.id() + "/resume", null);
        assertThat(ai.status()).isEqualTo(409);
        assertThat(ai.json().get("detail").asString()).contains("No handler for REVIEW");
        assertThat(ai.json().get("code").asString()).isEqualTo("NO_HANDLER");
        Api.Response enqueue = api.post("/api/jobs", "/api/jobs", "{\"type\":\"ASK\",\"pr\":1501}");
        assertThat(enqueue.status()).isEqualTo(400);
        assertThat(enqueue.json().get("code").asString()).isEqualTo("NO_HANDLER");
        queue.cancel(review.id());
    }

    /**
     * JOB-2: a job carries its run time on the monotonic clock beside its wall-clock span, and how long the Mac slept
     * within it, for the UI's "paused while the Mac slept for 47 min". A job that never ran has neither.
     */
    @Test
    void jobsCarryTheirRunTimeAndTheSleepWithinIt() {
        Job review = queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(1651), "d".repeat(40), "{}", JobPriority.USER));
        JdbcClient jdbc = JdbcClient.create(dataSource);
        try {
            JsonNode fresh =
                    api.get("/api/jobs/{id}", "/api/jobs/" + review.id()).json();
            assertThat(fresh.has("runMs") || fresh.has("sleptMs")).isFalse();

            jdbc.sql("UPDATE job SET run_ms = 900000, slept_ms = 2820000, error = ? WHERE id = ?")
                    .param("PAUSED_BY_SLEEP: the Mac slept 47 min during the call")
                    .param(review.id().value())
                    .update();
            for (JsonNode job : List.of(
                    api.get("/api/jobs/{id}", "/api/jobs/" + review.id()).json(),
                    one(
                            api.get("/api/jobs", "/api/jobs?pr=1651").json(),
                            review.id().value()))) {
                assertThat(job.get("runMs").asLong()).isEqualTo(900_000L);
                assertThat(job.get("sleptMs").asLong()).isEqualTo(2_820_000L);
            }
        } finally {
            queue.cancel(review.id());
        }
    }

    @Test
    void aiJobsCarryModelEffortTurnsAndTokensAndOtherJobsNone() {
        Job review = queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(1601), "c".repeat(40), "{}", JobPriority.USER));
        String sync = enqueue(1601);
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("""
                        UPDATE job SET model = 'claude-opus-5-5', effort = 'high', turns = 12, tokens_in = 2000000000,
                            tokens_out = 2000000000 WHERE id = ?
                        """).param(review.id().value()).update();
        // A deterministic job never shows them, whatever its row has
        jdbc.sql("UPDATE job SET model = 'x', effort = 'y', turns = 1, tokens_in = 1 WHERE id = ?")
                .param(sync)
                .update();
        try {
            for (JsonNode job : List.of(
                    api.get("/api/jobs/{id}", "/api/jobs/" + review.id()).json(),
                    one(
                            api.get("/api/jobs", "/api/jobs?pr=1601").json(),
                            review.id().value()))) {
                assertThat(job.get("model").asString()).isEqualTo("claude-opus-5-5");
                assertThat(job.get("effort").asString()).isEqualTo("high");
                assertThat(job.get("turns").asInt()).isEqualTo(12);
                assertThat(job.get("tokens").asLong()).isEqualTo(4_000_000_000L);
            }
            for (JsonNode job : List.of(
                    api.get("/api/jobs/{id}", "/api/jobs/" + sync).json(),
                    one(api.get("/api/jobs", "/api/jobs?pr=1601").json(), sync))) {
                assertThat(job.has("model")).isFalse();
                assertThat(job.has("effort")).isFalse();
                assertThat(job.has("turns")).isFalse();
                assertThat(job.has("tokens")).isFalse();
            }

            // An AI job that hasn't run yet has none of them either
            jdbc.sql("UPDATE job SET model = NULL, effort = NULL, turns = NULL, tokens_in = NULL, tokens_out = NULL"
                            + " WHERE id = ?")
                    .param(review.id().value())
                    .update();
            JsonNode fresh =
                    api.get("/api/jobs/{id}", "/api/jobs/" + review.id()).json();
            assertThat(fresh.has("model") || fresh.has("turns") || fresh.has("tokens"))
                    .isFalse();
        } finally {
            queue.cancel(review.id());
            gates.open(1601);
        }
    }

    @Test
    void recentEventsCarryTheirDetail() {
        String id = enqueue(1602);
        await("the handler to wait at its gate", () -> types(id).contains("gate-waiting"));
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("turn", 2);
        step.put("kind", "SUBMISSION");
        step.put("toolUseId", "toolu_1");
        step.put("tool", "mcp__skeptic__submit_finding");
        step.put("target", "1602-B1 <script>alert(1)</script>");
        step.put("findingId", "1602-B1");
        events.emit(JobId.of(id), "submission", "mcp__skeptic__submit_finding", Optional.of(step), OptionalLong.of(9));

        JsonNode detail = api.get("/api/jobs/{id}", "/api/jobs/" + id).json();
        JsonNode last =
                detail.get("recentEvents").get(detail.get("recentEvents").size() - 1);
        assertThat(last.get("type").asString()).isEqualTo("submission");
        assertThat(last.get("traceOffset").asLong()).isEqualTo(9);
        assertThat(last.get("detail").get("turn").asInt()).isEqualTo(2);
        assertThat(last.get("detail").get("kind").asString()).isEqualTo("SUBMISSION");
        // Text as stored, never HTML-escaped: the client renders it as text
        assertThat(last.get("detail").get("target").asString()).isEqualTo("1602-B1 <script>alert(1)</script>");
        assertThat(detail.get("recentEvents").get(0).has("detail")).isFalse();
        gates.open(1602);
    }

    private static JsonNode one(JsonNode jobs, String id) {
        return StreamSupport.stream(jobs.spliterator(), false)
                .filter(j -> j.get("id").asString().equals(id))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void badNewJobsAreRefused() {
        for (String body : List.of(
                "{}",
                "{\"type\":\"BOGUS\",\"pr\":1}",
                "{\"type\":\"SYNC\"}",
                "{\"type\":\"SYNC\",\"pr\":0}",
                "{\"type\":\"SYNC\",\"pr\":1,\"head\":\"ABC\"}",
                "{\"type\":\"SYNC\",\"pr\":1,\"params\":{\"evil\":true}}",
                "{\"type\":\"SYNC\",\"pr\":1,\"params\":{\"baseRef\":\"--upload-pack=x\"}}",
                "{\"type\":\"SYNC\",\"pr\":1,\"params\":{\"stackParents\":[\"x\"]}}",
                "{\"type\":\"REVIEW\",\"pr\":1}",
                "not json")) {
            Api.Response response = api.post("/api/jobs", "/api/jobs", body);
            assertThat(response.status()).as(body).isEqualTo(400);
            assertThat(response.contentType()).as(body).startsWith("application/problem+json");
        }
        assertThat(queue.list(JobFilter.forPr(1))).isEmpty();
    }

    private String enqueue(int pr) {
        Api.Response response = api.post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":" + pr + "}");
        assertThat(response.status()).isEqualTo(202);
        return response.json().get("id").asString();
    }

    private JobStatus status(String id) {
        return queue.findById(JobId.of(id)).orElseThrow().status();
    }

    private List<String> types(String id) {
        return eventTypes(api.get("/api/jobs/{id}", "/api/jobs/" + id).json());
    }

    private void awaitIdle() {
        await(
                "the queue to be idle",
                () -> queue.list(JobFilter.all()).stream()
                        .noneMatch(j -> j.type() == JobType.SYNC && !j.status().isTerminal()));
    }

    private static List<String> ids(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false)
                .map(j -> j.get("id").asString())
                .toList();
    }

    private static List<String> stages(JsonNode detail) {
        return StreamSupport.stream(detail.get("stages").spliterator(), false)
                .map(s -> s.get("stage").asString() + "=" + s.get("status").asString())
                .toList();
    }

    private static List<String> eventTypes(JsonNode detail) {
        return StreamSupport.stream(detail.get("recentEvents").spliterator(), false)
                .map(e -> e.get("type").asString())
                .toList();
    }
}
