package dev.joao.skeptic.app.api.jobs;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.SseClient.Frame;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code /api/jobs/{id}/events} over a real connection: ordered events with the sequence as the id, replay after
 * {@code Last-Event-ID} without duplicates, and the stream ending once the job is terminal. Every frame's data is
 * validated against the contract's {@code JobEvent} or {@code Job} schema.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = GateHandlerConfig.NO_GH)
@ActiveProfiles("test")
@Import(GateHandlerConfig.class)
class JobEventsSseTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration END = Duration.ofSeconds(10);

    @LocalServerPort
    int port;

    @Autowired
    JobQueue queue;

    @Autowired
    GateHandler gates;

    private final OpenApiContract contract = OpenApiContract.get();

    @AfterEach
    void openGates() {
        gates.openAll();
        await(
                "the queue to be idle",
                () -> queue.list(JobFilter.all()).stream()
                        .allMatch(j -> j.status().isTerminal()));
        gates.closeNewGates();
    }

    @Test
    void eventsArriveInOrderAndTheStreamEndsWhenTheJobSucceeds() throws Exception {
        JobId job = enqueue(2001);
        try (SseClient sse = SseClient.open(port, "/api/jobs/" + job + "/events", null)) {
            assertThat(sse.status()).isEqualTo(200);
            contract.assertValid(
                    "GET", "/api/jobs/{id}/events", 200, sse.contentType().orElse(null), "");
            await("the gate event", () -> eventTypes(sse.frames()).contains("gate-waiting"));

            gates.open(2001);
            assertThat(sse.awaitEnd(END)).as("the server closes the stream").isTrue();

            List<Frame> frames = sse.frames();
            frames.forEach(this::assertValid);
            assertThat(eventTypes(frames)).containsExactly("queued", "started", "gate-waiting", "succeeded");
            assertThat(sequences(frames)).containsExactly(1L, 2L, 3L, 4L);
            frames.stream()
                    .filter(f -> f.event().equals("job-event"))
                    .forEach(f -> assertThat(f.id())
                            .hasValue(Long.toString(data(f).get("sequence").asLong())));

            Frame last = frames.getLast();
            assertThat(last.event()).isEqualTo("end");
            assertThat(data(last).get("status").asString()).isEqualTo("SUCCEEDED");
            assertThat(frames.stream().filter(f -> f.event().equals("end"))).hasSize(1);
            // A job frame carries the new status before the end
            assertThat(frames.stream()
                            .filter(f -> f.event().equals("job"))
                            .map(f -> data(f).get("status").asString()))
                    .contains("RUNNING", "SUCCEEDED");
        }
    }

    @Test
    void reconnectingWithLastEventIdResumesWithoutDuplicates() throws Exception {
        JobId job = enqueue(2002);
        List<Long> seen = new ArrayList<>();
        String lastId;
        try (SseClient first = SseClient.open(port, "/api/jobs/" + job + "/events", null)) {
            await("the gate event", () -> eventTypes(first.frames()).contains("gate-waiting"));
            seen.addAll(sequences(first.frames()));
            lastId = first.frames().stream()
                    .flatMap(f -> f.id().stream())
                    .reduce((a, b) -> b)
                    .orElseThrow();
        }
        assertThat(seen).containsExactly(1L, 2L, 3L);
        assertThat(lastId).isEqualTo("3");

        // Progress while nobody listens
        gates.open(2002);
        await("the job to succeed", () -> status(job) == JobStatus.SUCCEEDED);

        try (SseClient second = SseClient.open(port, "/api/jobs/" + job + "/events", lastId)) {
            assertThat(second.awaitEnd(END)).isTrue();
            second.frames().forEach(this::assertValid);
            seen.addAll(sequences(second.frames()));
            assertThat(eventTypes(second.frames())).containsExactly("succeeded");
            assertThat(second.frames().getLast().event()).isEqualTo("end");
        }
        assertThat(seen).containsExactly(1L, 2L, 3L, 4L).doesNotHaveDuplicates();
    }

    @Test
    void aFinishedJobReplaysAfterTheLastEventIdThenEnds() throws Exception {
        JobId job = enqueue(2003);
        gates.open(2003);
        await("the job to succeed", () -> status(job) == JobStatus.SUCCEEDED);

        try (SseClient all = SseClient.open(port, "/api/jobs/" + job + "/events", null)) {
            assertThat(all.awaitEnd(END)).isTrue();
            assertThat(sequences(all.frames())).containsExactly(1L, 2L, 3L, 4L);
        }
        try (SseClient tail = SseClient.open(port, "/api/jobs/" + job + "/events", "2")) {
            assertThat(tail.awaitEnd(END)).isTrue();
            assertThat(sequences(tail.frames())).containsExactly(3L, 4L);
            assertThat(tail.frames().getLast().event()).isEqualTo("end");
        }
    }

    @Test
    void theStreamEndsWhenTheJobIsCancelled() throws Exception {
        JobId job = enqueue(2004);
        try (SseClient sse = SseClient.open(port, "/api/jobs/" + job + "/events", null)) {
            await("the gate event", () -> eventTypes(sse.frames()).contains("gate-waiting"));
            queue.cancel(job);
            assertThat(sse.awaitEnd(END)).isTrue();
            assertThat(eventTypes(sse.frames())).endsWith("cancelled");
            Frame end = sse.frames().getLast();
            assertThat(end.event()).isEqualTo("end");
            assertThat(data(end).get("status").asString()).isEqualTo("CANCELLED");
        }
    }

    @Test
    void unknownJobIsANotFoundProblem() throws Exception {
        try (SseClient sse = SseClient.open(port, "/api/jobs/01ARZ3NDEKTSV4RRFFQ69G5FAV/events", null)) {
            assertThat(sse.status()).isEqualTo(404);
            assertThat(sse.contentType()).hasValueSatisfying(t -> assertThat(t).startsWith("application/problem+json"));
        }
    }

    private void assertValid(Frame frame) {
        String schema = switch (frame.event()) {
            case "job-event" -> "JobEvent";
            case "job", "end" -> "Job";
            default -> throw new AssertionError("unexpected event " + frame.event());
        };
        assertThat(contract.validateSchema(schema, frame.data()))
                .as("%s %s", frame.event(), frame.data())
                .isEmpty();
    }

    private JobId enqueue(int pr) {
        // Nothing else of this PR may be running from an earlier test
        assertThat(queue.list(JobFilter.forPr(pr))).isEmpty();
        return queue.enqueue(new EnqueueRequest(
                        JobType.SYNC,
                        OptionalInt.of(pr),
                        "",
                        "{\"baseRef\":\"master\",\"pr\":" + pr + ",\"stackParents\":[]}",
                        JobPriority.USER))
                .id();
    }

    private JobStatus status(JobId job) {
        return queue.findById(job).orElseThrow().status();
    }

    private static JsonNode data(Frame frame) {
        return JSON.readTree(frame.data());
    }

    private static List<String> eventTypes(List<Frame> frames) {
        return frames.stream()
                .filter(f -> f.event().equals("job-event"))
                .map(f -> data(f).get("type").asString())
                .toList();
    }

    private static List<Long> sequences(List<Frame> frames) {
        return frames.stream()
                .filter(f -> f.event().equals("job-event"))
                .map(f -> data(f).get("sequence").asLong())
                .toList();
    }
}
