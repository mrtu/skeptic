package dev.joao.skeptic.ai.runner;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.stream.AssistantMessageEvent;
import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.ai.stream.SystemInitEvent;
import dev.joao.skeptic.ai.stream.TraceWriter.IndexEntry;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The runner findings of the wave 2b review (AI-4 A1, A2, A5, A6, A8, X1, X3) and the line cap of 2a A2. Waits
 * are on conditions: latches set by the runner's listener, the clock the runner reads, and process exit. The only
 * timeouts are hang guards far above any real wait.
 */
class ClaudeRunnerHardeningTest {
    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");
    /** A guard against a hang, never the thing a test measures. */
    private static final long HANG_GUARD_SECONDS = 120;

    private static final Predicate<ProcessSpec> CLAUDE = spec -> spec.command().contains("/opt/claude");

    @TempDir
    Path temp;

    private static RunRequest review(RunDirectory directory) {
        return RunRequest.review(
                directory,
                new PrNumber(101),
                RunnerFixtures.MODEL,
                "high",
                new BigDecimal("20"),
                RunnerFixtures.reviewExpectations());
    }

    private static RunRequest plain(RunDirectory directory) {
        return new RunRequest(
                directory,
                "hello",
                Optional.empty(),
                RunnerFixtures.MODEL,
                "high",
                new BigDecimal("20"),
                StartupExpectations.none(),
                0);
    }

    /**
     * A monotonic source a test advances by hand. It counts the reads made on each thread, so a test can wait until
     * the runner has looked at it again.
     */
    static final class Ticker implements LongSupplier {
        private final AtomicLong now = new AtomicLong(1_000_000_000L);
        private final Map<String, AtomicLong> reads = new ConcurrentHashMap<>();

        @Override
        public long getAsLong() {
            reads.computeIfAbsent(Thread.currentThread().getName(), k -> new AtomicLong())
                    .incrementAndGet();
            return now.get();
        }

        void advance(Duration duration) {
            now.addAndGet(duration.toNanos());
        }

        long reads(String thread) {
            AtomicLong count = reads.get(thread);
            return count == null ? 0 : count.get();
        }

        /** Waits until {@code thread} has read the source {@code more} more times than now. */
        void awaitReads(String thread, int more) throws InterruptedException {
            long target = reads(thread) + more;
            long guard = System.nanoTime() + TimeUnit.SECONDS.toNanos(HANG_GUARD_SECONDS);
            while (reads(thread) < target) {
                assertThat(System.nanoTime() - guard).as("hang guard").isNegative();
                Thread.sleep(10);
            }
        }
    }

    private ClaudeRunner fake(String runnerScenario, ProcessRunner processes, MutableClock clock) throws IOException {
        return fake(runnerScenario, processes, clock, new Ticker());
    }

    private ClaudeRunner fake(String runnerScenario, ProcessRunner processes, MutableClock clock, Ticker ticker)
            throws IOException {
        Files.createDirectories(temp.resolve("home"));
        return new ClaudeRunner(
                processes,
                clock,
                ticker,
                RunnerFixtures.fakeSettings(
                        RunnerFixtures.runnerScenario(runnerScenario), temp.resolve("home"), temp.resolve("args.json")),
                Optional::empty,
                RunnerFixtures.fastOptions());
    }

    private ClaudeRunner scripted(ScriptedProcessRunner scripted) {
        return new ClaudeRunner(
                scripted,
                new MutableClock(NOW),
                ClaudeSettings.vertex(Path.of("/opt/claude"), temp, "p", "global"),
                Optional::empty,
                RunnerFixtures.fastOptions());
    }

    private static String init(String model) {
        return "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"s1\",\"tools\":"
                + "[\"Bash\",\"Read\",\"Grep\",\"Glob\",\"Edit\",\"Write\",\"Skill\"],\"mcp_servers\":[],"
                + "\"model\":\"" + model + "\",\"permissionMode\":\"dontAsk\",\"skills\":[]}\n";
    }

    private static final String SUCCESS = "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,"
            + "\"terminal_reason\":\"completed\",\"num_turns\":1,\"total_cost_usd\":0.01}\n";

    /** A listener that opens a latch on the first event matching {@code match}. */
    private static RunListener on(Predicate<StreamEvent> match, CountDownLatch latch) {
        return new RunListener() {
            @Override
            public void onEvent(StreamEvent event, IndexEntry entry) {
                if (match.test(event)) {
                    latch.countDown();
                }
            }
        };
    }

    private static boolean isToolUse(StreamEvent event) {
        return event instanceof AssistantMessageEvent a
                && a.content().stream().anyMatch(b -> b instanceof AssistantMessageEvent.ToolUseBlock);
    }

    private static void awaitLatch(CountDownLatch latch) throws InterruptedException {
        assertThat(latch.await(HANG_GUARD_SECONDS, TimeUnit.SECONDS)).isTrue();
    }

    private static void assertKilled(RunOutcome outcome) {
        assertThat(outcome.exitCode())
                .hasValueSatisfying(code -> assertThat(code).isIn(143, 137));
        assertThat(outcome.traceIndex()).extracting(IndexEntry::type).doesNotContain("result");
    }

    // --- 2b A1: no system/init ---

    @Test
    void aResultWithoutSystemInitAborts() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        ClaudeRunner runner = scripted(new ScriptedProcessRunner().on(CLAUDE, ProcessResult.ok(SUCCESS)));

        RunOutcome outcome = runner.run(review(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("NO_SYSTEM_INIT");
        assertThat(outcome.resultSubtype()).contains("success");
    }

    @Test
    void aResultWithoutSystemInitAbortsEvenWhenNothingElseIsExpected() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        ClaudeRunner runner = scripted(new ScriptedProcessRunner().on(CLAUDE, ProcessResult.ok(SUCCESS)));

        RunOutcome outcome = runner.run(plain(directory));

        assertThat(outcome.reasonCode()).contains("NO_SYSTEM_INIT");
    }

    @Test
    void withInitAndAResultAPlainRunSucceeds() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        ClaudeRunner runner = scripted(
                new ScriptedProcessRunner().on(CLAUDE, ProcessResult.ok(init(RunnerFixtures.MODEL) + SUCCESS)));

        RunOutcome outcome = runner.run(plain(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void anOddInitShapeStillAbortsRatherThanPassing() throws Exception {
        // An init line whose shape changed (an object for the tools): still parsed, and the tool check fails
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        String odd = "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"s1\",\"tools\":{\"Bash\":true},"
                + "\"mcp_servers\":[],\"model\":\"" + RunnerFixtures.MODEL
                + "\",\"permissionMode\":\"dontAsk\",\"skills\":[]}\n";
        ClaudeRunner runner = scripted(new ScriptedProcessRunner().on(CLAUDE, ProcessResult.ok(odd + SUCCESS)));

        RunOutcome outcome = runner.run(plain(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("TOOL_MISSING");
    }

    @Test
    void aBuiltinToolNotAskedForAbortsTheRun() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        String wide = init(RunnerFixtures.MODEL).replace("\"Skill\"]", "\"Skill\",\"WebFetch\"]");
        ClaudeRunner runner = scripted(new ScriptedProcessRunner().on(CLAUDE, ProcessResult.ok(wide + SUCCESS)));

        RunOutcome outcome = runner.run(plain(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("UNEXPECTED_TOOL");
    }

    @Test
    void anExtraSkepticToolAbortsAnExactReview() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        ClaudeRunner runner = RunnerFixtures.runner(RunnerFixtures.fakeSettings(
                RunnerFixtures.scenario("success"), temp.resolve("home"), temp.resolve("a.json")));

        // The scenario's server lists plan, source and submit_finding
        RunOutcome exact = runner.run(RunRequest.review(
                directory,
                new PrNumber(101),
                RunnerFixtures.MODEL,
                "high",
                new BigDecimal("20"),
                StartupExpectations.reviewExact(Optional.of(RunnerFixtures.SKILL_VERSION), RunnerFixtures.MCP_TOOLS)));
        assertThat(exact.status()).isEqualTo(RunStatus.ABORTED);
        assertThat(exact.reasonCode()).contains("UNEXPECTED_MCP_TOOL");

        RunOutcome whole = runner.run(RunRequest.review(
                directory,
                new PrNumber(101),
                RunnerFixtures.MODEL,
                "high",
                new BigDecimal("20"),
                StartupExpectations.reviewExact(
                        Optional.of(RunnerFixtures.SKILL_VERSION),
                        java.util.List.of(
                                "mcp__skeptic__plan", "mcp__skeptic__source", "mcp__skeptic__submit_finding"))));
        assertThat(whole.status()).isEqualTo(RunStatus.SUCCEEDED);
    }

    // --- 2a A2 in the runner: claude's own stdout is read with the same cap ---

    @Test
    void anOverlongStdoutLineFailsTheRunWithoutHoldingIt() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        byte[] huge = new byte[dev.joao.skeptic.ai.internal.stream.LineReader.DEFAULT_MAX_LINE_BYTES + 1];
        Arrays.fill(huge, (byte) 'x');
        byte[] head = init(RunnerFixtures.MODEL).getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\n" + SUCCESS).getBytes(StandardCharsets.UTF_8);
        byte[] stdout = new byte[head.length + huge.length + tail.length];
        System.arraycopy(head, 0, stdout, 0, head.length);
        System.arraycopy(huge, 0, stdout, head.length, huge.length);
        System.arraycopy(tail, 0, stdout, head.length + huge.length, tail.length);
        ClaudeRunner runner = scripted(new ScriptedProcessRunner()
                .on(CLAUDE, new ProcessResult(0, stdout, new byte[0], Duration.ZERO, false)));

        RunOutcome outcome = runner.run(plain(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("STREAM_LINE_TOO_LONG");
        assertThat(Files.size(outcome.trace())).isLessThan(1024);
    }

    // --- 2b A2: process group ---

    @Test
    void aDetachedProcessDiesWithTheRunAndAPlantedLinkIsNotFollowed() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        ClaudeRunner runner = fake("leftovers", ProcessRunners.jdk(), new MutableClock(NOW));

        RunOutcome outcome = runner.run(review(directory));

        Path pidFile = directory.work().resolve("tmp/detached.pid");
        assertThat(pidFile).exists();
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        Optional<ProcessHandle> detached = ProcessHandle.of(pid);
        try {
            // The double fork reparented it to launchd, so it was never a descendant of claude: only the group kill
            // reaches it. Reaping it may lag the kill, so wait for its exit (bounded only as a hang guard)
            if (detached.isPresent()) {
                detached.get().onExit().get(HANG_GUARD_SECONDS, TimeUnit.SECONDS);
            }
            assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive)).isNotEqualTo(Optional.of(true));
        } finally {
            detached.ifPresent(ProcessHandle::destroyForcibly);
        }

        // 2b A6: the link is reported as skipped, and nothing was copied through it
        assertThat(outcome.reviewSnapshot())
                .extracting(RunOutcome.ReviewSnapshot::name)
                .doesNotContain("NO-ISSUE_pr_101_link.md");
        assertThat(outcome.skippedReviews()).singleElement().satisfies(s -> {
            assertThat(s.name()).isEqualTo("NO-ISSUE_pr_101_link.md");
            assertThat(s.reason()).contains("link");
        });
    }

    @Test
    void claudeIsStartedAsTheLeaderOfItsOwnProcessGroup() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        var scripted = new ScriptedProcessRunner().on(CLAUDE, ProcessResult.ok(SUCCESS));
        scripted(scripted).run(plain(directory));

        ProcessSpec spec = scripted.calls().stream().filter(CLAUDE).findFirst().orElseThrow();
        assertThat(spec.command().subList(0, 2)).containsExactly("/usr/bin/perl", "-e");
        assertThat(spec.command().get(2)).contains("setsid");
        assertThat(spec.command().get(3)).isEqualTo("--");
        assertThat(spec.command().get(4)).isEqualTo("/opt/claude");
        // The wrapper's watchdog holds this pipe: it must stay open while the run lives (F4-2)
        assertThat(spec.openStdin()).isTrue();
        // ... and the whole group is killed when it ends, whatever the outcome
        assertThat(scripted.calls())
                .filteredOn(s -> s.command().getFirst().equals("/bin/kill"))
                .extracting(ProcessSpec::command)
                .contains(java.util.List.of("/bin/kill", "-KILL", "--", "-4242"));
    }

    // --- wave 3 F4-1: a process that leaves claude's group ---

    /** Waits for {@code pid} to exit, then asserts it is gone. The bound is a hang guard only. */
    private static void assertDies(long pid) throws Exception {
        Optional<ProcessHandle> handle = ProcessHandle.of(pid);
        try {
            if (handle.isPresent()) {
                handle.get().onExit().get(HANG_GUARD_SECONDS, TimeUnit.SECONDS);
            }
            assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive)).isNotEqualTo(Optional.of(true));
        } finally {
            handle.ifPresent(ProcessHandle::destroyForcibly);
        }
    }

    private long escapedPid(RunDirectory directory) throws IOException {
        Path pidFile = directory.work().resolve("tmp/escaped.pid");
        assertThat(pidFile).exists();
        return Long.parseLong(Files.readString(pidFile).strip());
    }

    @Test
    void aProcessThatCallsSetsidAndDoubleForksDiesWithTheRun() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        ClaudeRunner runner = fake("escape-setsid", ProcessRunners.jdk(), new MutableClock(NOW));

        RunOutcome outcome = runner.run(review(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertDies(escapedPid(directory));
    }

    @Test
    void anEscapeeWhoseOnlyTraceIsItsWorkingDirectoryDies() throws Exception {
        // It cleared its environment and runs /bin/sleep: only lsof's cwd names the run root
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        ClaudeRunner runner = fake("escape-cwd", ProcessRunners.jdk(), new MutableClock(NOW));

        runner.run(review(directory));

        assertDies(escapedPid(directory));
    }

    @Test
    void anEscapeeWhoseOnlyTraceIsItsArgumentsDies() throws Exception {
        // It moved to /, cleared its environment and tails a file in work/tmp: only its arguments name the run root
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        ClaudeRunner runner = fake("escape-args", ProcessRunners.jdk(), new MutableClock(NOW));

        runner.run(review(directory));

        assertDies(escapedPid(directory));
    }

    @Test
    void anEscapeeInAGroupWhoseLeaderWasSeenAsADescendantDies() throws Exception {
        // The intermediate calls setsid and waits, a descendant of claude, until the runner has sampled its group.
        // Then it forks the escapee, which moves to /, clears its environment and outlives it: nothing names the run
        // root, only the recorded group reaches it
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        Path intermediate = directory.work().resolve("tmp/intermediate.pid");
        Path go = directory.work().resolve("tmp/go");
        ProcessRunner jdk = ProcessRunners.jdk();
        ProcessRunner watching = new ProcessRunner() {
            @Override
            public ProcessResult run(ProcessSpec spec) {
                boolean afterSetsid = Files.exists(intermediate);
                ProcessResult result = jdk.run(spec);
                List<String> command = spec.command();
                if (afterSetsid && command.getFirst().equals("/bin/ps") && command.contains("pid=,pgid=")) {
                    try {
                        String pid = Files.readString(intermediate).strip();
                        if (Arrays.asList(command.getLast().split(",")).contains(pid)) {
                            Files.writeString(go, "go");
                        }
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                }
                return result;
            }

            @Override
            public RunningProcess start(ProcessSpec spec) {
                return jdk.start(spec);
            }
        };
        ClaudeRunner runner = fake("escape-group", watching, new MutableClock(NOW));

        RunOutcome outcome = runner.run(review(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.SUCCEEDED);
        assertDies(escapedPid(directory));
    }

    // --- wave 3 F4-6: claude that can't be executed ---

    @Test
    void aClaudeThatCannotBeExecutedFailsToLaunch() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        Files.createDirectories(temp.resolve("home"));
        ClaudeRunner runner = new ClaudeRunner(
                ProcessRunners.jdk(),
                new MutableClock(NOW),
                ClaudeSettings.vertex(temp.resolve("no-such-claude"), temp.resolve("home"), "p", "global"),
                Optional::empty,
                RunnerFixtures.fastOptions());

        RunOutcome outcome = runner.run(review(directory));

        assertThat(outcome.status()).isEqualTo(RunStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("LAUNCH_FAILED");
        assertThat(outcome.reasonMessage())
                .hasValueSatisfying(m -> assertThat(m).contains("no-such-claude"));
    }

    // --- 2b A5: a decision before the handle is stored ---

    @Test
    void aCanaryHitBeforeTheProcessHandleIsStoredStillKillsClaude() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        CountDownLatch hit = new CountDownLatch(1);
        ProcessRunner jdk = ProcessRunners.jdk();
        // Connects to the canary port inside start(), and returns only once the runner has decided to abort
        ProcessRunner connectsFirst = new ProcessRunner() {
            @Override
            public ProcessResult run(ProcessSpec spec) {
                return jdk.run(spec);
            }

            @Override
            public RunningProcess start(ProcessSpec spec) {
                int port = Integer.parseInt(spec.environment().get("SKEPTIC_CANARY_PORT"));
                try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
                    assertThat(socket.isConnected()).isTrue();
                    awaitLatch(hit);
                } catch (IOException | InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                return jdk.start(spec);
            }
        };
        ClaudeRunner runner = fake("slow", connectsFirst, new MutableClock(NOW));

        RunHandle handle = runner.start(review(directory), new RunListener() {
            @Override
            public void onCanaryHit(RunOutcome.CanaryHit canaryHit) {
                hit.countDown();
            }
        });
        RunOutcome outcome = handle.await();

        assertThat(outcome.status()).isEqualTo(RunStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("SANDBOX_INACTIVE");
        // What this guards (2b A5) is that claude dies and never finishes. Under load the kill can win the race with
        // the exit capture, leaving no exit code, so check the process itself rather than the recorded exit
        long pid = handle.pid().orElseThrow();
        ProcessHandle.of(pid)
                .ifPresent(p -> p.onExit()
                        .completeOnTimeout(p, HANG_GUARD_SECONDS, TimeUnit.SECONDS)
                        .join());
        assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive)).isNotEqualTo(java.util.Optional.of(true));
        assertThat(outcome.traceIndex()).extracting(IndexEntry::type).doesNotContain("result");
    }

    // --- 2b A8, X3, wave 3 F4-3: deadlines on a monotonic source, not the wall clock ---

    @Test
    void theMaximumDurationIsMeasuredOnTheMonotonicSourceNotTheWallClock() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        MutableClock clock = new MutableClock(NOW);
        Ticker ticker = new Ticker();
        ClaudeRunner runner = fake("slow", ProcessRunners.jdk(), clock, ticker);
        CountDownLatch inBash = new CountDownLatch(1);

        RunHandle handle = runner.start(review(directory), on(ClaudeRunnerHardeningTest::isToolUse, inBash));
        awaitLatch(inBash);
        // The Mac slept for hours: the wall clock jumps, the monotonic source does not. The supervisor looks again
        // and the run goes on
        clock.advance(RunnerFixtures.fastOptions().maxDuration().multipliedBy(10));
        ticker.awaitReads("claude-supervisor", 4);
        assertThat(handle.await(Duration.ZERO)).isEmpty();

        ticker.advance(RunnerFixtures.fastOptions().maxDuration());
        RunOutcome outcome = handle.await();

        assertThat(outcome.status()).isEqualTo(RunStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("TIMEOUT");
        assertKilled(outcome);
    }

    @Test
    void theExpansionTimeoutIsMeasuredOnTheMonotonicSource() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        MutableClock clock = new MutableClock(NOW);
        Ticker ticker = new Ticker();
        ClaudeRunner runner = fake("no-expansion-slow", ProcessRunners.jdk(), clock, ticker);
        CountDownLatch inBash = new CountDownLatch(1);

        RunHandle handle = runner.start(review(directory), on(ClaudeRunnerHardeningTest::isToolUse, inBash));
        awaitLatch(inBash);
        // A wall clock jump and polls of the transcript, but no monotonic time: still no outcome
        clock.advance(RunnerFixtures.fastOptions().expansionTimeout().multipliedBy(10));
        ticker.awaitReads("claude-expansion", 4);
        assertThat(handle.await(Duration.ZERO)).isEmpty();
        ticker.advance(RunnerFixtures.fastOptions().expansionTimeout());
        RunOutcome outcome = handle.await();

        assertThat(outcome.status()).isEqualTo(RunStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("SKILL_EXPANSION_MISSING");
        assertKilled(outcome);
    }

    // --- X1: close ---

    @Test
    void closeStopsEveryLiveRunAndRefusesNewOnes() throws Exception {
        RunDirectory first = RunnerFixtures.runDirectory(temp.resolve("run1"));
        RunDirectory second = RunnerFixtures.runDirectory(temp.resolve("run2"));
        ClaudeRunner runner = fake("slow", ProcessRunners.jdk(), new MutableClock(NOW));
        CountDownLatch bothInBash = new CountDownLatch(2);
        RunHandle a = runner.start(review(first), on(ClaudeRunnerHardeningTest::isToolUse, bothInBash));
        RunHandle b = runner.start(review(second), on(ClaudeRunnerHardeningTest::isToolUse, bothInBash));
        awaitLatch(bothInBash);
        ProcessHandle pa = ProcessHandle.of(a.pid().orElseThrow()).orElseThrow();
        ProcessHandle pb = ProcessHandle.of(b.pid().orElseThrow()).orElseThrow();
        assertThat(runner.liveRuns()).isEqualTo(2);

        runner.close();

        for (RunHandle handle : java.util.List.of(a, b)) {
            Optional<RunOutcome> done = handle.await(Duration.ZERO);
            assertThat(done).as("close returns once every outcome is known").isPresent();
            assertThat(done.get().status()).isEqualTo(RunStatus.CANCELLED);
            assertThat(done.get().reasonCode()).contains("RUNNER_CLOSED");
            assertKilled(done.get());
        }
        assertThat(pa.isAlive()).isFalse();
        assertThat(pb.isAlive()).isFalse();
        assertThat(runner.liveRuns()).isZero();

        RunOutcome after = runner.run(review(RunnerFixtures.runDirectory(temp.resolve("run3"))));
        assertThat(after.status()).isEqualTo(RunStatus.REFUSED);
        assertThat(after.reasonCode()).contains("RUNNER_CLOSED");
        assertThat(after.exitCode()).isEmpty();
    }

    @Test
    void finishedRunsLeaveTheLiveSet() throws Exception {
        ClaudeRunner runner = RunnerFixtures.runner(RunnerFixtures.fakeSettings(
                RunnerFixtures.scenario("success"), temp.resolve("home"), temp.resolve("a.json")));
        CountDownLatch init = new CountDownLatch(1);
        RunHandle handle = runner.start(
                review(RunnerFixtures.runDirectory(temp.resolve("run"))), on(e -> e instanceof SystemInitEvent, init));
        handle.await();
        assertThat(runner.liveRuns()).isZero();
        runner.close();
    }
}
