package dev.joao.skeptic.ai.runner;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.stream.AssistantMessageEvent;
import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.ai.stream.TraceWriter.IndexEntry;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Cancel, the pre-flight gate and assertions driven by a scripted process. */
class ClaudeRunnerControlTest {
    /** The {@code claude} call, behind the process-group wrapper. */
    private static final java.util.function.Predicate<dev.joao.skeptic.core.process.ProcessSpec> CLAUDE =
            spec -> spec.command().contains("/opt/claude");

    @TempDir
    Path temp;

    private RunRequest review(RunDirectory directory) {
        return RunRequest.review(
                directory,
                new PrNumber(101),
                RunnerFixtures.MODEL,
                "high",
                new BigDecimal("20"),
                RunnerFixtures.reviewExpectations());
    }

    @Test
    void cancelDuringARunStopsTheWholeProcessTree() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        Files.createDirectories(temp.resolve("home"));
        ClaudeRunner runner = RunnerFixtures.runner(RunnerFixtures.fakeSettings(
                RunnerFixtures.runnerScenario("slow"), temp.resolve("home"), temp.resolve("args.json")));
        CountDownLatch inBash = new CountDownLatch(1);
        List<String> types = new CopyOnWriteArrayList<>();
        RunHandle handle = runner.start(review(directory), new RunListener() {
            @Override
            public void onEvent(StreamEvent event, IndexEntry entry) {
                types.add(entry.type());
                if (event instanceof AssistantMessageEvent a
                        && a.content().stream().anyMatch(b -> b instanceof AssistantMessageEvent.ToolUseBlock)) {
                    inBash.countDown();
                }
            }
        });

        assertThat(inBash.await(120, TimeUnit.SECONDS)).isTrue();
        long pid = handle.pid().orElseThrow();
        ProcessHandle root = ProcessHandle.of(pid).orElseThrow();
        List<ProcessHandle> tree = root.descendants().toList();
        assertThat(tree).as("the fake's sleep is a child").isNotEmpty();

        handle.cancel();
        RunOutcome outcome = handle.await();

        assertThat(outcome.status()).isEqualTo(RunStatus.CANCELLED);
        assertThat(outcome.reasonCode()).contains("CANCELLED");
        // Killed during the 60-second pause, not run to the end (A8: what happened, not how long it took)
        assertThat(outcome.exitCode())
                .hasValueSatisfying(code -> assertThat(code).isIn(143, 137));
        assertThat(root.isAlive()).isFalse();
        for (ProcessHandle child : tree) {
            // A hang guard only: the child was signalled before cancel returned
            child.onExit().get(120, TimeUnit.SECONDS);
            assertThat(child.isAlive()).as("child " + child.pid()).isFalse();
        }
        assertThat(types).startsWith("system", "assistant");
        assertThat(types).doesNotContain("result");
    }

    @Test
    void cancelAfterTheRunEndedKeepsItsOutcome() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        ClaudeRunner runner = RunnerFixtures.runner(RunnerFixtures.fakeSettings(
                RunnerFixtures.scenario("success"), temp.resolve("home"), temp.resolve("args.json")));
        RunHandle handle = runner.start(review(directory), RunListener.none());
        RunOutcome first = handle.await();
        handle.cancel();
        assertThat(handle.await()).isSameAs(first);
        assertThat(first.status()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void refusedWhileThePreflightGateIsClosed() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        Path argsLog = temp.resolve("args.json");
        ClaudeRunner runner = new ClaudeRunner(
                ProcessRunners.jdk(),
                new MutableClock(Instant.parse("2026-12-04T10:00:00Z")),
                RunnerFixtures.fakeSettings(RunnerFixtures.scenario("success"), temp.resolve("home"), argsLog),
                () -> Optional.of("the pre-flight canary has not run"),
                RunnerFixtures.fastOptions());

        RunOutcome outcome = runner.run(review(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.REFUSED);
        assertThat(outcome.reasonCode()).contains("PREFLIGHT_NOT_PASSED");
        assertThat(outcome.reasonMessage()).contains("the pre-flight canary has not run");
        assertThat(outcome.exitCode()).isEmpty();
        assertThat(argsLog).doesNotExist();
        assertThat(outcome.trace()).doesNotExist();
    }

    @Test
    void modelMismatchInSystemInitAborts() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        String init = "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"s1\",\"tools\":"
                + "[\"Bash\",\"Read\",\"Grep\",\"Glob\",\"Edit\",\"Write\",\"Skill\",\"mcp__skeptic__plan\",\"mcp__skeptic__submit_finding\"],\"mcp_servers\":"
                + "[{\"name\":\"skeptic\",\"status\":\"connected\",\"source\":\"dynamic\"}],\"model\":\"claude-sonnet-5-5\","
                + "\"permissionMode\":\"dontAsk\",\"skills\":[\"code-review\"]}\n";
        var scripted = new ScriptedProcessRunner().on(CLAUDE, ProcessResult.ok(init));
        ClaudeRunner runner = new ClaudeRunner(
                scripted,
                new MutableClock(Instant.parse("2026-12-04T10:00:00Z")),
                ClaudeSettings.vertex(Path.of("/opt/claude"), temp, "p", "global"),
                Optional::empty,
                RunnerFixtures.fastOptions());

        RunOutcome outcome = runner.run(review(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("MODEL_MISMATCH");
        assertThat(scripted.calls()).filteredOn(CLAUDE).singleElement().satisfies(spec -> {
            assertThat(spec.inheritEnvironment()).isFalse();
            assertThat(spec.workingDirectory()).isEqualTo(directory.repo());
            assertThat(spec.environment())
                    .containsEntry("CLAUDE_CONFIG_DIR", directory.config().toString());
        });
    }

    @Test
    void anotherServersMcpToolAborts() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        String init = "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"s1\",\"tools\":"
                + "[\"Bash\",\"Read\",\"Grep\",\"Glob\",\"Edit\",\"Write\",\"Skill\",\"mcp__skeptic__plan\",\"mcp__skeptic__submit_finding\",\"mcp__github__create_issue\"],"
                + "\"mcp_servers\":[{\"name\":\"skeptic\",\"status\":\"connected\",\"source\":\"dynamic\"}],"
                + "\"model\":\"claude-opus-5-5\",\"permissionMode\":\"dontAsk\",\"skills\":[\"code-review\"]}\n";
        var scripted = new ScriptedProcessRunner().on(CLAUDE, ProcessResult.ok(init));
        ClaudeRunner runner = new ClaudeRunner(
                scripted,
                new MutableClock(Instant.parse("2026-12-04T10:00:00Z")),
                ClaudeSettings.vertex(Path.of("/opt/claude"), temp, "p", "global"),
                Optional::empty,
                RunnerFixtures.fastOptions());

        RunOutcome outcome = runner.run(review(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("UNEXPECTED_MCP_TOOL");
    }

    @Test
    void aCrashBeforeSystemInitAbortsWithTheStderr() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        var scripted = new ScriptedProcessRunner().on(CLAUDE, ProcessResult.failed(1, "Vertex credentials expired"));
        ClaudeRunner runner = new ClaudeRunner(
                scripted,
                new MutableClock(Instant.parse("2026-12-04T10:00:00Z")),
                ClaudeSettings.vertex(Path.of("/opt/claude"), temp, "p", "global"),
                Optional::empty,
                RunnerFixtures.fastOptions());

        RunOutcome outcome = runner.run(review(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("NO_SYSTEM_INIT");
        assertThat(outcome.reasonMessage())
                .hasValueSatisfying(m -> assertThat(m).contains("Vertex credentials expired"));
        assertThat(outcome.exitCode()).contains(1);
    }

    @Test
    void noResultEventAfterACleanInitIsAFailure() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        String init = "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"s1\",\"tools\":"
                + "[\"Bash\",\"Read\",\"Grep\",\"Glob\",\"Edit\",\"Write\",\"Skill\"],\"mcp_servers\":[],"
                + "\"model\":\"claude-opus-5-5\",\"permissionMode\":\"dontAsk\",\"skills\":[]}\n";
        var scripted = new ScriptedProcessRunner()
                .on(
                        CLAUDE,
                        new ProcessResult(
                                1,
                                init.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                                "Vertex credentials expired".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                                Duration.ZERO,
                                false));
        ClaudeRunner runner = new ClaudeRunner(
                scripted,
                new MutableClock(Instant.parse("2026-12-04T10:00:00Z")),
                ClaudeSettings.vertex(Path.of("/opt/claude"), temp, "p", "global"),
                Optional::empty,
                RunnerFixtures.fastOptions());

        RunOutcome outcome = runner.run(new RunRequest(
                directory,
                "hello",
                Optional.empty(),
                RunnerFixtures.MODEL,
                "high",
                new BigDecimal("20"),
                StartupExpectations.none(),
                0));

        assertThat(outcome.status()).isEqualTo(RunStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("NO_RESULT");
        assertThat(outcome.reasonMessage())
                .hasValueSatisfying(m -> assertThat(m).contains("Vertex credentials expired"));
    }

    @Test
    void aLaunchFailureIsReported() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        ClaudeRunner runner = new ClaudeRunner(
                new ScriptedProcessRunner(),
                new MutableClock(Instant.parse("2026-12-04T10:00:00Z")),
                ClaudeSettings.vertex(Path.of("/opt/claude"), temp, "p", "global"),
                Optional::empty,
                RunnerFixtures.fastOptions());

        RunOutcome outcome = runner.run(review(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("LAUNCH_FAILED");
    }
}
