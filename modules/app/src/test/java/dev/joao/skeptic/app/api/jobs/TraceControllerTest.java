package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wave UXa review, X-1: {@code GET /api/jobs/{id}/trace} serves a step's input and result from the agent's raw
 * stream, which holds what the UI must never show. Every line is rebuilt from the blocks a step shows, cleaned, cut
 * and with the run's paths hidden, only this job's trace is read, and an offset outside it is refused.
 */
class TraceControllerTest {

    static final String ID = "01J00000000000000000000001";
    static final String OTHER = "01J00000000000000000000002";
    static final String HOME = "/Users/someone";
    static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path runRoot;

    final FakeJobs fake = new FakeJobs();
    Path run;
    TraceController controller;
    final List<Long> offsets = new ArrayList<>();

    @BeforeEach
    void setUp() {
        run = runRoot.resolve(ID);
        controller = new TraceController(
                fake.queue,
                runRoot,
                new StaticListableBeanFactory().getBeanProvider(ReviewRuns.class),
                Optional.of(HOME));
        fake.put(FakeJobs.job(ID, JobType.REVIEW, 7, JobStatus.RUNNING));
        fake.put(FakeJobs.job(OTHER, JobType.REVIEW, 7, JobStatus.RUNNING));
    }

    /** Writes the trace, one event a line, and keeps each line's offset. */
    Path trace(Path dir, String... lines) throws IOException {
        Files.createDirectories(dir.resolve("repo"));
        StringBuilder text = new StringBuilder();
        offsets.clear();
        for (String line : lines) {
            offsets.add((long) text.toString().getBytes(StandardCharsets.UTF_8).length);
            text.append(line).append('\n');
        }
        return Files.writeString(dir.resolve("trace.jsonl"), text.toString());
    }

    String repo() {
        return run.toAbsolutePath().normalize().resolve("repo").toString();
    }

    TraceController.TraceJson get(String id, Long from, Integer max) {
        TraceController.TraceJson slice = controller.trace(id, from, max);
        OpenApiContract.get()
                .assertValid("GET", "/api/jobs/{id}/trace", 200, "application/json", JSON.writeValueAsString(slice));
        return slice;
    }

    JsonNode line(TraceController.TraceJson slice, int i) {
        return JSON.readTree(slice.lines().get(i).text());
    }

    String init() {
        return "{\"type\":\"system\",\"subtype\":\"init\",\"cwd\":\"" + repo()
                + "\",\"tools\":[\"Read\"],\"mcp_servers\":[],\"env\":{\"TOKEN\":\"init-secret\"}}";
    }

    @Test
    void aStepsInputAndResultAreServedAndNothingElseOfTheirLines() throws IOException {
        trace(
                run,
                init(),
                "{\"type\":\"user\",\"message\":{\"role\":\"user\",\"content\":\"/code-review 7\\n## Addendum: since the"
                        + " last review\\naddendum-secret\"}}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"thinking\",\"thinking\":\"thinking-secret\"},"
                        + "{\"type\":\"text\",\"text\":\"Reading it\"},{\"type\":\"tool_use\",\"id\":\"tu_1\",\"name\":\"Read\","
                        + "\"input\":{\"file_path\":\"" + repo() + "/src/A.java\",\"limit\":40}}]}}",
                "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"tu_1\","
                        + "\"content\":[{\"type\":\"text\",\"text\":\"class A {}\"},{\"type\":\"image\",\"source\":{}}]},"
                        + "{\"type\":\"text\",\"text\":\"user-text-secret\"}]}}",
                "{\"type\":\"result\",\"subtype\":\"success\",\"total_cost_usd\":1.5,\"result\":\"result-secret\"}");

        TraceController.TraceJson slice = get(ID, 0L, null);

        assertThat(slice.lines())
                .extracting(TraceController.LineJson::byteOffset)
                .containsExactlyElementsOf(offsets);
        assertThat(slice.toByte()).isEqualTo(slice.totalBytes());
        String all = JSON.writeValueAsString(slice);
        assertThat(all)
                .doesNotContain("init-secret")
                .doesNotContain("addendum-secret")
                .doesNotContain("thinking-secret")
                .doesNotContain("user-text-secret")
                .doesNotContain("result-secret")
                .doesNotContain(runRoot.toString())
                .doesNotContain("\"thinking\"");
        assertThat(slice.lines().get(0).text()).as("system/init").isEmpty();
        assertThat(slice.lines().get(1).text())
                .as("the prompt and its addendum")
                .isEmpty();
        assertThat(slice.lines().get(4).text()).as("result").isEmpty();

        JsonNode use = line(slice, 2).path("message").path("content");
        assertThat(use).hasSize(2);
        assertThat(use.get(0).path("text").asString()).isEqualTo("Reading it");
        assertThat(use.get(1).path("name").asString()).isEqualTo("Read");
        assertThat(use.get(1).path("id").asString()).isEqualTo("tu_1");
        assertThat(use.get(1).path("input").path("file_path").asString()).isEqualTo("src/A.java");
        assertThat(use.get(1).path("input").path("limit").asInt()).isEqualTo(40);

        JsonNode result = line(slice, 3).path("message").path("content");
        assertThat(result).hasSize(1);
        assertThat(result.get(0).path("type").asString()).isEqualTo("tool_result");
        assertThat(result.get(0).path("tool_use_id").asString()).isEqualTo("tu_1");
        assertThat(result.get(0).path("content").asString()).isEqualTo("class A {}");
    }

    @Test
    void stringsAreCleanedCutAndHideTheRunAndTheHomeDirectory() throws IOException {
        String bash = "cd " + repo() + "/sub && cat " + HOME + "/.ssh/id_rsa \\u001b[31mred\\u001b[0m"
                + " \\u202eevil\\u2028next\\u200b\\u0007 " + run.toAbsolutePath() + "/control/mcp.json";
        String big = "x".repeat(20_000);
        trace(
                run,
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"tu_2\",\"name\":\"Bash\","
                        + "\"input\":{\"command\":\"" + bash
                        + "\"}},{\"type\":\"tool_use\",\"id\":\"tu_3\",\"name\":\"Read\","
                        + "\"input\":{\"file_path\":\"/etc/passwd\",\"path\":\"../../outside\"}}]}}",
                "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"tu_2\","
                        + "\"is_error\":true,\"content\":\"" + big + "\"}]}}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"tu_4\",\"name\":\"Write\","
                        + "\"input\":{\"content\":\"" + big + "\"}}]}}");

        TraceController.TraceJson slice = get(ID, 0L, null);

        JsonNode uses = line(slice, 0).path("message").path("content");
        String command = uses.get(0).path("input").path("command").asString();
        assertThat(command)
                .startsWith("cd sub && cat ~/.ssh/id_rsa red ")
                .contains("evilnext")
                .endsWith("(run)/control/mcp.json")
                .doesNotContain("\u001b")
                .doesNotContain("‮")
                .doesNotContain(" ")
                .doesNotContain("​")
                .doesNotContain("\u0007");
        assertThat(uses.get(1).path("input").path("file_path").asString()).isEqualTo(TraceSlices.OUTSIDE);
        assertThat(uses.get(1).path("input").path("path").asString()).isEqualTo(TraceSlices.OUTSIDE);

        JsonNode result = line(slice, 1).path("message").path("content").get(0);
        assertThat(result.path("is_error").asBoolean()).isTrue();
        assertThat(result.path("content").asString().getBytes(StandardCharsets.UTF_8))
                .hasSizeLessThanOrEqualTo(TraceSlices.STEP_BYTES);
        assertThat(result.path("content").asString()).endsWith(TraceText.ELLIPSIS);

        JsonNode longInput =
                line(slice, 2).path("message").path("content").get(0).path("input");
        assertThat(longInput.isString())
                .as("an input past the cap is its cut JSON text")
                .isTrue();
        assertThat(longInput.asString().getBytes(StandardCharsets.UTF_8))
                .hasSizeLessThanOrEqualTo(TraceSlices.STEP_BYTES);
        assertThat(slice.lines())
                .allSatisfy(l -> assertThat(l.text().getBytes(StandardCharsets.UTF_8))
                        .hasSizeLessThan(3 * TraceSlices.STEP_BYTES));
    }

    @Test
    void aSliceIsWholeLinesFromTheOffsetWithinItsBytesAndTheFirstLineIsAlwaysWhole() throws IOException {
        String step = "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"step %d\"}]}}";
        Path file = trace(run, step.formatted(1), step.formatted(2), step.formatted(3));
        // A last line the runner is still writing, with no newline yet
        Files.writeString(file, "{\"type\":\"assistant\",\"message\":", java.nio.file.StandardOpenOption.APPEND);

        TraceController.TraceJson second = get(ID, offsets.get(1), 1);
        assertThat(second.lines()).hasSize(1);
        assertThat(second.lines().getFirst().byteOffset()).isEqualTo(offsets.get(1));
        assertThat(line(second, 0)
                        .path("message")
                        .path("content")
                        .get(0)
                        .path("text")
                        .asString())
                .isEqualTo("step 2");
        assertThat(second.toByte()).isEqualTo(offsets.get(2));

        TraceController.TraceJson inside = get(ID, offsets.get(1) + 3, null);
        assertThat(inside.lines().getFirst().byteOffset())
                .as("an offset inside a line starts at the next one")
                .isEqualTo(offsets.get(2));
        assertThat(inside.lines())
                .as("the last line, still being written, waits for the next slice")
                .hasSize(1);

        TraceController.TraceJson end = get(ID, inside.totalBytes(), null);
        assertThat(end.lines()).isEmpty();
    }

    @Test
    void anOffsetOutsideTheTraceOrABadLimitIsRefused() throws IOException {
        trace(run, init());
        long size = Files.size(run.resolve("trace.jsonl"));
        for (Runnable call : List.<Runnable>of(
                () -> controller.trace(ID, size + 1, null),
                () -> controller.trace(ID, -1L, null),
                () -> controller.trace(ID, 0L, 0),
                () -> controller.trace(ID, 0L, TraceSlices.MAX_BYTES + 1))) {
            assertThatThrownBy(call::run)
                    .isInstanceOfSatisfying(
                            ErrorResponseException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        }
    }

    @Test
    void onlyThisJobsOwnTraceIsReadNeverThroughALink(@TempDir Path elsewhere) throws IOException {
        trace(runRoot.resolve(OTHER), init());
        assertThatThrownBy(() -> controller.trace(ID, 0L, null))
                .as("another job's trace is not this job's")
                .isInstanceOfSatisfying(
                        ErrorResponseException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(404));

        Path secret = trace(elsewhere, init());
        Files.createDirectories(run);
        Files.createSymbolicLink(run.resolve("trace.jsonl"), secret);
        assertThatThrownBy(() -> controller.trace(ID, 0L, null))
                .isInstanceOfSatisfying(
                        ErrorResponseException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(404));

        Files.delete(run.resolve("trace.jsonl"));
        Files.delete(run);
        Files.createSymbolicLink(run, elsewhere);
        assertThatThrownBy(() -> controller.trace(ID, 0L, null))
                .as("a run directory that is a link")
                .isInstanceOfSatisfying(
                        ErrorResponseException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(404));

        for (String id : List.of("../" + ID, "01J0000000000000000000000/", "not-a-job")) {
            assertThatThrownBy(() -> controller.trace(id, 0L, null))
                    .isInstanceOfSatisfying(
                            ErrorResponseException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        }
    }

    @Test
    void aJobThatIsNotAnAiJobHasNoTrace() throws IOException {
        String sync = "01J00000000000000000000003";
        fake.put(FakeJobs.job(sync, JobType.SYNC, 7, JobStatus.SUCCEEDED));
        trace(runRoot.resolve(sync), init());
        assertThatThrownBy(() -> controller.trace(sync, 0L, null))
                .isInstanceOfSatisfying(
                        ErrorResponseException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
    }

    /**
     * Wave UXb review, F25-6: the live trace's steps hid credentials and read a path starting with {@code ~} as outside
     * the run, the endpoint did not, so a step said {@code Authorization: [redacted]} and its detail the token.
     */
    @Test
    void aSliceHidesCredentialsAndAHomePathAsTheStepsDo() throws IOException {
        trace(
                run,
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"tu_5\",\"name\":\"Bash\","
                        + "\"input\":{\"command\":\"curl -H 'Authorization: Bearer tok-123' https://x?token=abc123"
                        + " ghp_abcdefghijklmnopqrstuvwxyz0123\"}},"
                        + "{\"type\":\"tool_use\",\"id\":\"tu_6\",\"name\":\"Read\",\"input\":{\"file_path\":\"~/.ssh/id_rsa\"}},"
                        + "{\"type\":\"text\",\"text\":\"export API_KEY=sk-abcdefghijklmnopqrstuvwxyz\"}]}}",
                "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"tu_5\","
                        + "\"content\":\"password=hunter2 Bearer tok-456\"}]}}");

        TraceController.TraceJson slice = get(ID, 0L, null);

        String all = JSON.writeValueAsString(slice);
        assertThat(all)
                .doesNotContain("tok-123", "abc123", "ghp_abcdefghij", "sk-abcdefghij", "hunter2", "tok-456")
                .contains("[redacted]");
        JsonNode uses = line(slice, 0).path("message").path("content");
        assertThat(uses.get(0).path("input").path("command").asString()).contains("Authorization: [redacted]");
        assertThat(uses.get(1).path("input").path("file_path").asString()).isEqualTo(TraceSlices.OUTSIDE);
    }

    /**
     * Wave UXb review, smaller: a slice was bounded by what it read, not by what it answered, so one line of a thousand
     * blocks, each cut to 4 KB, answered megabytes. A rebuilt line is bounded, and says how many blocks it left out.
     */
    @Test
    void aLineOfManyBlocksIsBoundedByWhatItAnswers() throws IOException {
        String block = "{\"type\":\"text\",\"text\":\"" + "z".repeat(5_000) + "\"}";
        StringBuilder blocks = new StringBuilder();
        for (int i = 0; i < 1_020; i++) {
            blocks.append(i == 0 ? "" : ",").append(block);
        }
        trace(run, "{\"type\":\"assistant\",\"message\":{\"content\":[" + blocks + "]}}");

        TraceController.TraceJson slice = get(ID, 0L, null);

        assertThat(slice.lines()).hasSize(1);
        String text = slice.lines().getFirst().text();
        assertThat(text.getBytes(StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(TraceSlices.LINE_BYTES + 200);
        JsonNode content = line(slice, 0).path("message").path("content");
        assertThat(content.get(content.size() - 1).path("text").asString()).contains("more blocks not shown");
    }

    @Test
    void aLineTooLongToReadIsAnsweredEmptyAndTheNextSliceGoesOn() throws IOException {
        Files.createDirectories(run);
        String huge = "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"content\":\""
                + "y".repeat(TraceSlices.MAX_LINE_BYTES + 10) + "\"}]}}";
        String after = "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"after\"}]}}";
        Files.writeString(run.resolve("trace.jsonl"), huge + "\n" + after + "\n");

        TraceController.TraceJson slice = get(ID, 0L, null);

        assertThat(slice.lines()).hasSize(1);
        assertThat(slice.lines().getFirst().text()).isEmpty();
        TraceController.TraceJson next = get(ID, slice.toByte(), null);
        assertThat(line(next, 0)
                        .path("message")
                        .path("content")
                        .get(0)
                        .path("text")
                        .asString())
                .isEqualTo("after");
    }

    @Test
    void aReviewsCanaryHitsFailItAndAnEndedReviewWithoutOnePasses() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        List<ReviewRuns.CanaryHit> hits = new ArrayList<>();
        beans.addBean("runs", runs(hits));
        TraceController withRuns =
                new TraceController(fake.queue, runRoot, beans.getBeanProvider(ReviewRuns.class), Optional.of(HOME));

        assertThat(validCanary(withRuns, ID).verdict())
                .as("running, no hit yet")
                .isEqualTo("pending");
        hits.add(new ReviewRuns.CanaryHit(
                1, Instant.parse("2026-12-10T10:00:00Z"), RunOutcome.CanaryHit.Phase.DURING_BASH, true));
        TraceController.CanaryJson failed = validCanary(withRuns, ID);
        assertThat(failed.verdict()).isEqualTo("fail");
        assertThat(failed.attempts())
                .containsExactly(
                        new TraceController.AttemptJson(Instant.parse("2026-12-10T10:00:00Z"), true, "DURING_BASH"));

        hits.clear();
        fake.status(JobId.of(ID), JobStatus.SUCCEEDED);
        assertThat(validCanary(withRuns, ID).verdict()).isEqualTo("pass");

        String sync = "01J00000000000000000000003";
        fake.put(FakeJobs.job(sync, JobType.SYNC, 7, JobStatus.SUCCEEDED));
        assertThatThrownBy(() -> withRuns.canary(sync))
                .isInstanceOfSatisfying(
                        ErrorResponseException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
    }

    private static TraceController.CanaryJson validCanary(TraceController controller, String id) {
        TraceController.CanaryJson canary = controller.canary(id);
        OpenApiContract.get()
                .assertValid("GET", "/api/jobs/{id}/canary", 200, "application/json", JSON.writeValueAsString(canary));
        return canary;
    }

    private static ReviewRuns runs(List<ReviewRuns.CanaryHit> hits) {
        return new ReviewRuns() {
            @Override
            public Optional<ReviewRun> find(JobId job) {
                return Optional.of(new ReviewRun(
                        job,
                        PrNumber.of(7),
                        CommitSha.of("a".repeat(40)),
                        CommitSha.of("b".repeat(40)),
                        Path.of("/runs", job.value()),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        0,
                        0,
                        JobStatus.RUNNING,
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Instant.EPOCH,
                        Optional.empty()));
            }

            @Override
            public List<Call> calls(JobId job) {
                return List.of();
            }

            @Override
            public List<Denial> denials(JobId job) {
                return List.of();
            }

            @Override
            public List<CanaryHit> canaryHits(JobId job) {
                return List.copyOf(hits);
            }

            @Override
            public List<dev.joao.skeptic.core.finding.FindingSubmission> submissions(JobId job) {
                return List.of();
            }
        };
    }
}
