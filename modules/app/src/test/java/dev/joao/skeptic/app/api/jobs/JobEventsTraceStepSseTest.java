package dev.joao.skeptic.app.api.jobs;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.SseClient.Frame;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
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
 * Trace steps over {@code /api/jobs/{id}/events} (UX-4): a {@code job-event}'s data carries its {@code TraceStep}
 * detail, valid against the contract, and a client that reconnects with {@code Last-Event-ID} receives the steps it
 * missed with their details, in order and once.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = GateHandlerConfig.NO_GH)
@ActiveProfiles("test")
@Import(GateHandlerConfig.class)
class JobEventsTraceStepSseTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration END = Duration.ofSeconds(10);

    @LocalServerPort
    int port;

    @Autowired
    JobQueue queue;

    @Autowired
    JobEventStream events;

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
    void aReconnectingClientReceivesTheMissedStepsWithTheirDetail() throws Exception {
        JobId job = enqueue(2101);
        String lastId;
        try (SseClient first = SseClient.open(port, "/api/jobs/" + job + "/events", null)) {
            await("the gate event", () -> types(first.frames()).contains("gate-waiting"));
            events.emit(job, "tool-use", "Read", Optional.of(read()), OptionalLong.of(100));
            await("the first step", () -> types(first.frames()).contains("tool-use"));
            Frame step = first.frames().stream()
                    .filter(f -> f.event().equals("job-event")
                            && data(f).get("type").asString().equals("tool-use"))
                    .findFirst()
                    .orElseThrow();
            assertValid(step);
            assertThat(data(step).get("detail").toString()).isEqualTo(JSON.writeValueAsString(read()));
            lastId = step.id().orElseThrow();
        }

        // Steps while nobody listens
        events.emit(job, "tool-result", "Read ok", Optional.of(outcome()), OptionalLong.of(200));
        events.emit(job, "usage", "tokens in 1200, out 30, est. $0.0123", Optional.of(usage()), OptionalLong.of(300));
        events.emit(job, "note", "no detail");

        try (SseClient second = SseClient.open(port, "/api/jobs/" + job + "/events", lastId)) {
            await("the missed steps", () -> types(second.frames()).contains("note"));
            List<Frame> replayed = second.frames().stream()
                    .filter(f -> f.event().equals("job-event"))
                    .toList();
            replayed.forEach(this::assertValid);
            assertThat(replayed)
                    .extracting(f -> data(f).get("type").asString())
                    .containsExactly("tool-result", "usage", "note");
            assertThat(replayed)
                    .extracting(f -> data(f).get("sequence").asLong())
                    .containsExactly(
                            Long.parseLong(lastId) + 1, Long.parseLong(lastId) + 2, Long.parseLong(lastId) + 3);
            assertThat(data(replayed.get(0)).get("detail").toString()).isEqualTo(JSON.writeValueAsString(outcome()));
            assertThat(data(replayed.get(1)).get("detail").toString()).isEqualTo(JSON.writeValueAsString(usage()));
            assertThat(data(replayed.get(1)).get("traceOffset").asLong()).isEqualTo(300);
            assertThat(data(replayed.get(2)).has("detail")).isFalse();

            gates.open(2101);
            assertThat(second.awaitEnd(END)).isTrue();
        }
    }

    private static Map<String, Object> read() {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("turn", 1L);
        step.put("kind", "TOOL");
        step.put("toolUseId", "toolu_01");
        step.put("tool", "Read");
        step.put("target", "src/<b>Main</b>.java");
        return step;
    }

    private static Map<String, Object> outcome() {
        Map<String, Object> step = new LinkedHashMap<>(read());
        step.put("outcome", "DENIED");
        return step;
    }

    private static Map<String, Object> usage() {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("turn", 1L);
        step.put("kind", "USAGE");
        step.put("tokensIn", 1200L);
        step.put("tokensOut", 30L);
        step.put("costUsd", 0.0123);
        step.put("estimated", true);
        return step;
    }

    private void assertValid(Frame frame) {
        assertThat(contract.validateSchema("JobEvent", frame.data()))
                .as("%s", frame.data())
                .isEmpty();
    }

    private JobId enqueue(int pr) {
        assertThat(queue.list(JobFilter.forPr(pr))).isEmpty();
        return queue.enqueue(new EnqueueRequest(
                        JobType.SYNC,
                        OptionalInt.of(pr),
                        "",
                        "{\"baseRef\":\"master\",\"pr\":" + pr + ",\"stackParents\":[]}",
                        JobPriority.USER))
                .id();
    }

    private static JsonNode data(Frame frame) {
        return JSON.readTree(frame.data());
    }

    private static List<String> types(List<Frame> frames) {
        return frames.stream()
                .filter(f -> f.event().equals("job-event"))
                .map(f -> data(f).get("type").asString())
                .toList();
    }
}
