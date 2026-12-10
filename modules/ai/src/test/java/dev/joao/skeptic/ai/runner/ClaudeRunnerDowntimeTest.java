package dev.joao.skeptic.ai.runner;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.stream.AssistantMessageEvent;
import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.ai.stream.TraceWriter.IndexEntry;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.MutableClock;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A {@code claude} call across the Mac's sleep or a network loss ends {@link RunStatus#INTERRUPTED}, resumable, with
 * {@code PAUSED_BY_SLEEP} or {@code NETWORK_LOST}, never {@code FAILED} (JOB-2). fake-claude plays the stream, and the
 * test's own wall clock and monotonic source stand for the sleep: nothing sleeps for real.
 */
class ClaudeRunnerDowntimeTest {
    private static final String INIT =
            "{\"type\":\"system\",\"subtype\":\"init\",\"mcp_servers\":[{\"name\":\"skeptic\","
                    + "\"status\":\"connected\",\"source\":\"dynamic\"}],\"tools\":[\"Bash\",\"Read\",\"Grep\",\"Glob\",\"Edit\","
                    + "\"Write\",\"Skill\",\"mcp__skeptic__plan\",\"mcp__skeptic__submit_finding\"],\"cwd\":\"/r\","
                    + "\"session_id\":\"s-net\",\"model\":\"claude-opus-5-5\",\"permissionMode\":\"dontAsk\","
                    + "\"skills\":[\"code-review\"]}";
    private static final String ASSISTANT = "{\"type\":\"assistant\",\"message\":{\"role\":\"assistant\",\"content\":"
            + "[{\"type\":\"text\",\"text\":\"Reading the diff\"}],\"type\":\"message\",\"model\":\"claude-opus-5-5\","
            + "\"usage\":{\"input_tokens\":10,\"output_tokens\":5}},\"session_id\":\"s-net\"}";

    @TempDir
    Path temp;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T03:25:00Z"));
    private final AtomicLong nanos = new AtomicLong(7_000_000_000L);

    private static String result(String text, double cost) {
        return "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":true,\"total_cost_usd\":" + cost
                + ",\"num_turns\":3,\"session_id\":\"s-net\",\"result\":\"" + text + "\",\"terminal_reason\":\"error\","
                + "\"usage\":{\"input_tokens\":100,\"cache_creation_input_tokens\":0,\"cache_read_input_tokens\":0,"
                + "\"output_tokens\":20},\"permission_denials\":[]}";
    }

    /** {@code delay} seconds of pause after a line, as fake-claude reads it. */
    private static String delayed(String line, int delay) {
        return line.substring(0, line.length() - 1) + ",\"delay\":" + delay + "}";
    }

    private Path scenario(int exitCode, String... lines) throws IOException {
        Path dir = Files.createDirectories(temp.resolve("scenario"));
        Files.writeString(dir.resolve("scenario.json"), "{\"exit_code\": " + exitCode + ", \"expansion\": \"\"}");
        Files.writeString(dir.resolve("trace.jsonl"), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        return dir;
    }

    private RunOutcome run(Path scenario, RunnerOptions options, Consumer<StreamEvent> onEvent) throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        Files.createDirectories(temp.resolve("home"));
        ClaudeRunner runner = new ClaudeRunner(
                ProcessRunners.jdk(),
                clock,
                nanos::get,
                RunnerFixtures.fakeSettings(scenario, temp.resolve("home"), temp.resolve("args.json")),
                Optional::empty,
                options);
        RunRequest request = RunRequest.review(
                directory,
                new PrNumber(101),
                RunnerFixtures.MODEL,
                "high",
                new BigDecimal("20"),
                StartupExpectations.none());
        return runner.start(request, new RunListener() {
                    @Override
                    public void onEvent(StreamEvent event, IndexEntry entry) {
                        onEvent.accept(event);
                    }
                })
                .await();
    }

    private static RunnerOptions options() {
        return new RunnerOptions(
                Duration.ofSeconds(5),
                Duration.ofSeconds(5),
                Duration.ofHours(3),
                PriceTable.defaults(),
                Duration.ofMinutes(30),
                Duration.ofSeconds(30));
    }

    private static boolean isAssistant(StreamEvent event) {
        return event instanceof AssistantMessageEvent;
    }

    @Test
    void aConnectionErrorIsANetworkLossAndTheCallCostIsKept() throws Exception {
        Path scenario = scenario(1, INIT, ASSISTANT, result("API Error: Connection error.", 0.42));

        RunOutcome outcome = run(scenario, options(), event -> {});

        assertThat(outcome.status()).isEqualTo(RunStatus.INTERRUPTED);
        assertThat(outcome.reasonCode()).contains("NETWORK_LOST");
        assertThat(outcome.reasonMessage())
                .hasValueSatisfying(m ->
                        assertThat(m).contains("API Error: Connection error.").contains("resum"));
        assertThat(outcome.sessionId()).contains("s-net");
        assertThat(outcome.callCostUsd()).isEqualTo(0.42);
    }

    @Test
    void aDnsFailureOnStderrWithoutAResultIsANetworkLoss() throws Exception {
        Path scenario = scenario(1, INIT, ASSISTANT);
        // fake-claude prints nothing on stderr: the wrapper's stderr log is what the runner reads
        RunOutcome outcome = run(scenario, options(), event -> {
            if (isAssistant(event)) {
                appendStderr("Error: getaddrinfo ENOTFOUND aiplatform.googleapis.com\n");
            }
        });

        assertThat(outcome.status()).isEqualTo(RunStatus.INTERRUPTED);
        assertThat(outcome.reasonCode()).contains("NETWORK_LOST");
    }

    @Test
    void anErrorOtherThanTheNetworkWithoutASleepStillFails() throws Exception {
        Path scenario = scenario(1, INIT, ASSISTANT, result("Unexpected crash", 0.03));

        RunOutcome outcome = run(scenario, options(), event -> {});

        assertThat(outcome.status()).isEqualTo(RunStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("CLAUDE_ERROR");
    }

    @Test
    void aFailureRightAfterASleepIsPausedBySleep() throws Exception {
        Path scenario = scenario(1, INIT, ASSISTANT, result("API Error: Request was aborted.", 0.40));

        RunOutcome outcome = run(scenario, options(), event -> {
            if (isAssistant(event)) {
                // The Mac sleeps 47 min between the last message and the failure
                clock.advance(Duration.ofMinutes(47));
            }
        });

        assertThat(outcome.status()).isEqualTo(RunStatus.INTERRUPTED);
        assertThat(outcome.reasonCode()).contains("PAUSED_BY_SLEEP");
        assertThat(outcome.reasonMessage())
                .hasValueSatisfying(m -> assertThat(m).contains("47 min").contains("API Error: Request was aborted."));
        assertThat(outcome.callCostUsd()).isEqualTo(0.40);
    }

    @Test
    void aSleepIsBlamedBeforeTheNetworkItCut() throws Exception {
        Path scenario = scenario(1, INIT, ASSISTANT, result("API Error: Connection error.", 0.40));

        RunOutcome outcome = run(scenario, options(), event -> {
            if (isAssistant(event)) {
                clock.advance(Duration.ofMinutes(20));
            }
        });

        assertThat(outcome.reasonCode()).contains("PAUSED_BY_SLEEP");
    }

    @Test
    void aSleepLongBeforeTheFailureIsNotBlamed() throws Exception {
        Path scenario = scenario(1, INIT, ASSISTANT, ASSISTANT, result("Unexpected crash", 0.03));
        int[] seen = {0};

        RunOutcome outcome = run(scenario, options(), event -> {
            if (isAssistant(event) && seen[0]++ == 0) {
                // Slept after the first message, then the second came: the run went on after the wake
                clock.advance(Duration.ofMinutes(47));
            }
        });

        assertThat(outcome.status()).isEqualTo(RunStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("CLAUDE_ERROR");
    }

    @Test
    void loadMovesBothClocksAndIsNoSleep() throws Exception {
        Path scenario = scenario(1, INIT, ASSISTANT, result("Unexpected crash", 0.03));

        RunOutcome outcome = run(scenario, options(), event -> {
            if (isAssistant(event)) {
                clock.advance(Duration.ofMinutes(10));
                nanos.addAndGet(Duration.ofMinutes(10).toNanos());
            }
        });

        assertThat(outcome.status()).isEqualTo(RunStatus.FAILED);
    }

    @Test
    void aCallSilentForTheStallTimeoutAfterASleepIsStoppedAndPausedBySleep() throws Exception {
        Path scenario = scenario(0, INIT, delayed(ASSISTANT, 60), result("never", 0.0));

        RunOutcome outcome = run(scenario, options(), event -> {
            if (isAssistant(event)) {
                // Asleep for an hour, then 30 minutes awake with the connection dead and nothing written
                clock.advance(Duration.ofHours(1).plusMinutes(30));
                nanos.addAndGet(Duration.ofMinutes(30).toNanos());
            }
        });

        assertThat(outcome.status()).isEqualTo(RunStatus.INTERRUPTED);
        assertThat(outcome.reasonCode()).contains("PAUSED_BY_SLEEP");
        assertThat(outcome.reasonMessage())
                .hasValueSatisfying(m -> assertThat(m).contains("no output"));
        assertThat(outcome.exitCode())
                .hasValueSatisfying(code -> assertThat(code).isIn(143, 137));
    }

    @Test
    void aCallSilentForTheStallTimeoutWithoutASleepIsANetworkLoss() throws Exception {
        Path scenario = scenario(0, INIT, delayed(ASSISTANT, 60), result("never", 0.0));

        RunOutcome outcome = run(scenario, options(), event -> {
            if (isAssistant(event)) {
                clock.advance(Duration.ofMinutes(30));
                nanos.addAndGet(Duration.ofMinutes(30).toNanos());
            }
        });

        assertThat(outcome.status()).isEqualTo(RunStatus.INTERRUPTED);
        assertThat(outcome.reasonCode()).contains("NETWORK_LOST");
    }

    @Test
    void aSleepAloneNeverStopsACallThatGoesOn() throws Exception {
        Path scenario = scenario(0, INIT, delayed(ASSISTANT, 1), successResult());

        RunOutcome outcome = run(scenario, options(), event -> {
            if (isAssistant(event)) {
                // A long sleep, and less than the stall timeout of run time: the call goes on after the wake
                clock.advance(Duration.ofHours(8));
                nanos.addAndGet(Duration.ofMinutes(29).toNanos());
            }
        });

        assertThat(outcome.status()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void theDefaultsStopASilentCallAfterThirtyMinutesOfRunTime() {
        assertThat(RunnerOptions.defaults().stallTimeout()).isEqualTo(Duration.ofMinutes(30));
        assertThat(RunnerOptions.defaults().sleepThreshold()).isEqualTo(Duration.ofSeconds(30));
        assertThat(List.of(RunStatus.values())).contains(RunStatus.INTERRUPTED);
    }

    private static String successResult() {
        return "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"total_cost_usd\":0.05,"
                + "\"num_turns\":1,\"session_id\":\"s-net\",\"result\":\"done\",\"terminal_reason\":\"completed\","
                + "\"usage\":{\"input_tokens\":1,\"cache_creation_input_tokens\":0,\"cache_read_input_tokens\":0,"
                + "\"output_tokens\":1},\"permission_denials\":[]}";
    }

    private void appendStderr(String text) {
        try {
            Path log = temp.resolve("run").resolve("claude-stderr.log");
            Files.writeString(
                    log,
                    text,
                    StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
