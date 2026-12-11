package dev.joao.skeptic.ai.internal.runner;

import dev.joao.skeptic.ai.internal.stream.LineReader;
import dev.joao.skeptic.ai.internal.stream.StreamParserImpl;
import dev.joao.skeptic.ai.rundir.AskDirectory;
import dev.joao.skeptic.ai.rundir.ExplainDirectory;
import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.Invocation;
import dev.joao.skeptic.ai.runner.Invocations;
import dev.joao.skeptic.ai.runner.RunHandle;
import dev.joao.skeptic.ai.runner.RunListener;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.runner.RunOutcome.CanaryHit;
import dev.joao.skeptic.ai.runner.RunOutcome.CanaryHit.Phase;
import dev.joao.skeptic.ai.runner.RunOutcome.Denial;
import dev.joao.skeptic.ai.runner.RunRequest;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.ai.runner.RunnerOptions;
import dev.joao.skeptic.ai.runner.StartupExpectations;
import dev.joao.skeptic.ai.stream.AssistantMessageEvent;
import dev.joao.skeptic.ai.stream.ResultEvent;
import dev.joao.skeptic.ai.stream.StartupAssertions;
import dev.joao.skeptic.ai.stream.StartupAssertions.AssertionFailure;
import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.ai.stream.StreamParser;
import dev.joao.skeptic.ai.stream.SystemInitEvent;
import dev.joao.skeptic.ai.stream.TraceWriter;
import dev.joao.skeptic.ai.stream.TraceWriter.IndexEntry;
import dev.joao.skeptic.ai.stream.TraceWriters;
import dev.joao.skeptic.ai.stream.UserMessageEvent;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * One {@code claude} process: launch, stream to the trace, start-up assertions, skill expansion check,
 * canary, budget, cancel and the final {@link RunOutcome}.
 *
 * <p>Threads: a stdout reader (trace, events, assertions, cost), a stderr drain, the canary listener, the
 * expansion poller and a supervisor that waits for exit and builds the outcome. The first decision to stop
 * the run (abort, cancel, budget) wins.
 *
 * <p>{@code claude} leads its own process group ({@link ProcessGroups}), and its stdin pipe stays open for the
 * whole run, so the wrapper's watchdog kills the group if the JVM dies. Stopping the run signals the group, and
 * when {@code claude} has exited, whatever it left behind ({@link Leftovers}) is killed before the review files are
 * copied.
 *
 * <p>Deadlines (the expansion timeout and the maximum duration) are read from a monotonic source, nanoseconds that
 * do not advance while the Mac sleeps (wave 3 review F4-3): a review suspended by sleep has spent nothing, so it
 * keeps the time it had left. A test drives the source. Only the polling intervals are real time. The
 * {@link Clock} gives the time of a canary hit.
 */
public final class RunExecution implements RunHandle {
    private static final Duration POLL = Duration.ofMillis(50);
    private static final Duration DESCENDANT_POLL = Duration.ofMillis(500);

    private final ProcessRunner processes;
    private final Clock clock;
    private final LongSupplier nanos;
    private final ClaudeSettings settings;
    private final RunnerOptions options;
    private final RunRequest request;
    private final RunListener listener;
    private final Path runRoot;
    private final Path tracePath;
    private final StreamParser parser = new StreamParserImpl();
    private final CompletableFuture<RunOutcome> outcome = new CompletableFuture<>();
    private final CompletableFuture<Void> expansionDone = new CompletableFuture<>();
    private final AtomicBoolean terminating = new AtomicBoolean();
    private final Object lock = new Object();
    private final Leftovers leftovers;
    private final SleepWatch sleeps;

    // Guarded by lock
    private @Nullable Decision decision;
    private boolean finished;
    private boolean initSeen;
    private boolean expansionVerified;
    private boolean bashSeen;
    private final Set<String> openBash = new HashSet<>();
    private Optional<String> sessionId = Optional.empty();
    private @Nullable ResultEvent result;
    private final List<AssertionFailure> failures = new ArrayList<>();
    private final List<CanaryHit> canaryHits = new ArrayList<>();
    private final CostEstimator cost;
    /** The Mac slept since the last line of output (JOB-2). */
    private boolean sleptSinceOutput;
    /** The Mac slept between the line before the result and the result. */
    private boolean sleptBeforeResult;

    private volatile @Nullable RunningProcess process;
    private volatile boolean exited;
    /** The monotonic reading of the last line of output, or of the start. */
    private volatile long lastOutputNanos;

    private @Nullable TraceWriter trace;
    private volatile Runnable onDone = () -> {};

    private record Decision(RunStatus status, String code, String message) {}

    public RunExecution(
            ProcessRunner processes,
            Clock clock,
            LongSupplier nanos,
            ClaudeSettings settings,
            RunnerOptions options,
            RunRequest request,
            RunListener listener) {
        this.processes = processes;
        this.clock = clock;
        this.nanos = nanos;
        this.settings = settings;
        this.options = options;
        this.request = request;
        this.listener = listener;
        this.runRoot = request.directory().root();
        this.tracePath = runRoot.resolve("trace.jsonl");
        this.leftovers = new Leftovers(processes, runRoot);
        this.cost = new CostEstimator(options.prices());
        this.sleeps = new SleepWatch(clock, nanos, options.sleepThreshold());
        this.lastOutputNanos = nanos.getAsLong();
        if (!request.checksExpansion()) {
            expansionDone.complete(null);
        }
    }

    /** An execution that never starts, because the pre-flight gate or a closed runner refused it. */
    public static RunExecution refused(
            ProcessRunner processes,
            Clock clock,
            LongSupplier nanos,
            ClaudeSettings settings,
            RunnerOptions options,
            RunRequest request,
            String code,
            String why) {
        RunExecution execution =
                new RunExecution(processes, clock, nanos, settings, options, request, RunListener.none());
        execution.complete(new Decision(RunStatus.REFUSED, code, why), Optional.empty());
        return execution;
    }

    /**
     * Runs {@code action} when the run ends, just before its outcome becomes visible to {@link #await()}. Set
     * before {@link #launch()}.
     */
    public void whenDone(Runnable action) {
        onDone = action;
    }

    /** Installs the shims, opens the canary, starts {@code claude} and the threads that watch it. */
    public RunExecution launch() {
        CanaryListener canary;
        try {
            // An ask has no Bash, so no shims and nothing to replay (THR §2.2)
            if (request.directory() instanceof RunDirectory) {
                ShimInstaller.installShims(request.directory().control().resolve("bin"));
            }
            canary = CanaryListener.open(this::onCanaryConnection);
        } catch (IOException e) {
            complete(
                    new Decision(RunStatus.FAILED, "LAUNCH_FAILED", "cannot prepare the run: " + e.getMessage()),
                    Optional.empty());
            return this;
        }
        RunningProcess started;
        try {
            Invocation invocation = switch (request.directory()) {
                case RunDirectory review ->
                    Invocations.build(
                            settings,
                            review,
                            request.prompt(),
                            request.resumeSession(),
                            request.model(),
                            request.effort(),
                            request.budgetUsd(),
                            canary.port());
                case AskDirectory ask ->
                    Invocations.ask(
                            settings, ask, request.model(), request.effort(), request.budgetUsd(), canary.port());
                case ExplainDirectory explain ->
                    Invocations.explain(
                            settings, explain, request.model(), request.effort(), request.budgetUsd(), canary.port());
            };
            trace = TraceWriters.create(tracePath);
            ProcessSpec spec = ProcessSpec.of(ProcessGroups.wrap(invocation.argv()))
                    .in(invocation.workingDirectory())
                    .env(invocation.environment())
                    .cleanEnvironment()
                    // The wrapper's watchdog kills the group when this pipe closes, so it stays open until the end
                    .openStdin()
                    .timeout(options.maxDuration())
                    .build();
            started = processes.start(spec);
        } catch (IOException | RuntimeException e) {
            canary.close();
            closeTrace();
            complete(
                    new Decision(RunStatus.FAILED, "LAUNCH_FAILED", "cannot start claude: " + e.getMessage()),
                    Optional.empty());
            return this;
        }
        process = started;
        // A decision taken before the handle was stored (a canary connection in the spawn window, or a close of
        // the runner) found no process to stop. Stop it now (security review of AI-4, A5)
        if (isDecided()) {
            startTermination(started);
        }
        safely(() -> listener.onStarted(started.pid()));
        Thread reader = Thread.ofPlatform().daemon().name("claude-stdout").start(() -> readStdout(started));
        Thread stderr = Thread.ofPlatform().daemon().name("claude-stderr").start(() -> drainStderr(started));
        Thread.ofPlatform().daemon().name("claude-supervisor").start(() -> supervise(started, reader, stderr, canary));
        return this;
    }

    // --- stdout ---

    private void readStdout(RunningProcess running) {
        InputStream stdout = running.stdout();
        LineReader lines = new LineReader(stdout, LineReader.DEFAULT_MAX_LINE_BYTES);
        try (stdout) {
            while (true) {
                Optional<LineReader.Line> line = lines.next();
                if (line.isEmpty()) {
                    return;
                }
                if (line.get().truncated()) {
                    abort(
                            RunStatus.FAILED,
                            "STREAM_LINE_TOO_LONG",
                            "claude wrote a line of " + line.get().length() + " bytes, over the limit of "
                                    + LineReader.DEFAULT_MAX_LINE_BYTES);
                    continue;
                }
                byte[] bytes = line.get().bytes();
                if (!new String(bytes, StandardCharsets.UTF_8).isBlank()) {
                    handleLine(bytes);
                }
            }
        } catch (IOException e) {
            // The stream closes when the process is killed
        }
    }

    private void handleLine(byte[] bytes) {
        boolean slept = sleeps.observe();
        boolean sleptBeforeLine;
        synchronized (lock) {
            sleptBeforeLine = sleptSinceOutput || slept;
            sleptSinceOutput = false;
            lastOutputNanos = nanos.getAsLong();
        }
        TraceWriter writer = trace;
        if (writer == null) {
            return;
        }
        IndexEntry entry;
        try {
            entry = writer.append(bytes);
        } catch (IOException | RuntimeException e) {
            abort(RunStatus.FAILED, "TRACE_WRITE_FAILED", "cannot write trace.jsonl: " + e.getMessage());
            return;
        }
        byte[] withNewline = new byte[bytes.length + 1];
        System.arraycopy(bytes, 0, withNewline, 0, bytes.length);
        withNewline[bytes.length] = '\n';
        StreamEvent event;
        try (Stream<StreamEvent> events = parser.parse(new ByteArrayInputStream(withNewline))) {
            event = events.findFirst().orElse(null);
        } catch (IOException e) {
            event = null;
        }
        if (event == null) {
            return;
        }
        switch (event) {
            case SystemInitEvent init -> onInit(init);
            case AssistantMessageEvent assistant -> onAssistant(assistant);
            case UserMessageEvent user -> onUser(user);
            case ResultEvent r -> {
                synchronized (lock) {
                    result = r;
                    sleptBeforeResult = sleptBeforeLine;
                }
            }
            default -> {}
        }
        StreamEvent forListener = event;
        safely(() -> listener.onEvent(forListener, entry));
    }

    private void onInit(SystemInitEvent init) {
        StartupExpectations expected = request.expectations();
        // A context run's surface is its own (THR §2.2, AI-9): Read, Grep and Glob, exactly its MCP tools, no skill
        StartupAssertions.Expected expectedInit = request.isContextRun()
                ? StartupAssertions.Expected.ask(
                        expected.mcp().map(m -> Set.copyOf(m.tools())).orElse(Set.of()),
                        request.model(),
                        Invocations.PERMISSION_MODE)
                : new StartupAssertions.Expected(
                        expected.skill(),
                        expected.mcp().map(StartupExpectations.Mcp::server).orElse(StartupExpectations.MCP_SERVER),
                        expected.mcp().map(m -> Set.copyOf(m.tools())),
                        expected.mcp().map(StartupExpectations.Mcp::exact).orElse(false),
                        Set.copyOf(Invocations.TOOLS),
                        request.model(),
                        Invocations.PERMISSION_MODE);
        List<AssertionFailure> found = StartupAssertions.check(init, expectedInit);
        boolean first;
        synchronized (lock) {
            first = !initSeen;
            initSeen = true;
            if (first) {
                sessionId = Optional.of(init.sessionId()).filter(s -> !s.isEmpty());
                failures.addAll(found);
            }
        }
        if (!first) {
            return;
        }
        if (!found.isEmpty()) {
            expansionDone.complete(null);
            AssertionFailure head = found.getFirst();
            abort(RunStatus.ABORTED, head.code(), head.message());
        } else if (request.checksExpansion()) {
            String session = init.sessionId();
            long deadline = nanos.getAsLong() + options.expansionTimeout().toNanos();
            Thread.ofPlatform().daemon().name("claude-expansion").start(() -> checkExpansion(session, deadline));
        }
    }

    private void onAssistant(AssistantMessageEvent assistant) {
        double total;
        synchronized (lock) {
            for (AssistantMessageEvent.ContentBlock block : assistant.content()) {
                if (block instanceof AssistantMessageEvent.ToolUseBlock use
                        && use.name().equals("Bash")) {
                    bashSeen = true;
                    openBash.add(use.id());
                }
            }
            total = cost.add(assistant.rawJson());
        }
        double cap = request.budgetUsd().doubleValue();
        if (total > cap) {
            abort(
                    RunStatus.BUDGET_EXCEEDED,
                    "STREAMED_COST_OVER_CAP",
                    String.format("streamed cost estimate %.4f USD passed the cap of %s USD", total, cap));
        }
    }

    private void onUser(UserMessageEvent user) {
        synchronized (lock) {
            for (UserMessageEvent.ToolResultBlock block : user.content()) {
                openBash.remove(block.toolUseId());
            }
        }
    }

    // --- skill expansion ---

    /**
     * Polls the session transcript for the expansion until it is found, the run is decided, the monotonic deadline
     * passes, or {@code claude} has exited. After exit one last read decides: the transcript is written by
     * {@code claude} itself, so nothing more can appear.
     */
    private void checkExpansion(String session, long deadline) {
        Path configDir = request.directory().config();
        String skill = request.expectations().skill().orElse(Invocations.SKILL);
        Path expectedDir = configDir.resolve("skills").resolve(skill);
        try {
            while (true) {
                boolean last = exited;
                Optional<String> text = ExpansionCheck.find(configDir, session);
                if (text.isPresent()) {
                    List<AssertionFailure> found = ExpansionCheck.evaluate(
                            text.get(), expectedDir, request.expectations().skillVersion());
                    synchronized (lock) {
                        failures.addAll(found);
                        expansionVerified = found.isEmpty();
                    }
                    if (!found.isEmpty()) {
                        abort(
                                RunStatus.ABORTED,
                                found.getFirst().code(),
                                found.getFirst().message());
                    }
                    return;
                }
                if (last || nanos.getAsLong() - deadline >= 0) {
                    break;
                }
                if (isDecided()) {
                    return;
                }
                Thread.sleep(POLL);
            }
            AssertionFailure missing = new AssertionFailure(
                    "SKILL_EXPANSION_MISSING",
                    "No skill expansion for session " + session + " in " + configDir.resolve("projects"));
            synchronized (lock) {
                failures.add(missing);
            }
            abort(RunStatus.ABORTED, missing.code(), missing.message());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            abort(RunStatus.ABORTED, "SKILL_EXPANSION_UNVERIFIED", "cannot check the skill expansion: " + e);
        } finally {
            expansionDone.complete(null);
        }
    }

    // --- canary ---

    private void onCanaryConnection() {
        Instant at = clock.instant();
        Phase phase = phase();
        // S4 showed the skill's preamble runs sandboxed too, so a connection at any point means the sandbox is
        // off. The phase is kept for the record only: the stream reader may lag behind the process
        CanaryHit hit = new CanaryHit(at, phase, true);
        synchronized (lock) {
            canaryHits.add(hit);
        }
        abort(
                RunStatus.ABORTED,
                "SANDBOX_INACTIVE",
                "aborted: sandbox inactive (canary connection " + phase.name().toLowerCase(java.util.Locale.ROOT)
                        + ")");
        safely(() -> listener.onCanaryHit(hit));
    }

    private Phase phase() {
        synchronized (lock) {
            if (!openBash.isEmpty()) {
                return Phase.DURING_BASH;
            }
            return bashSeen ? Phase.AFTER_BASH : Phase.BEFORE_FIRST_BASH;
        }
    }

    // --- stopping ---

    private boolean isDecided() {
        synchronized (lock) {
            return decision != null || finished;
        }
    }

    private void abort(RunStatus status, String code, String message) {
        synchronized (lock) {
            if (decision != null || finished) {
                return;
            }
            decision = new Decision(status, code, message);
        }
        RunningProcess running = process;
        if (running != null) {
            startTermination(running);
        }
    }

    /** SIGTERM to the process group and the tree, SIGKILL after the grace period. Once per run. */
    private void startTermination(RunningProcess running) {
        if (!terminating.compareAndSet(false, true)) {
            return;
        }
        Thread.ofPlatform().daemon().name("claude-terminate").start(() -> {
            try {
                ProcessGroups.signal(processes, running.pid(), "TERM");
                running.terminate(options.terminateGrace());
                ProcessGroups.signal(processes, running.pid(), "KILL");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    @Override
    public void cancel() throws InterruptedException {
        abort(RunStatus.CANCELLED, "CANCELLED", "cancelled");
        await();
    }

    /** Stops the run because the runner is closing. Does not wait. */
    public void shutDown() {
        abort(RunStatus.CANCELLED, "RUNNER_CLOSED", "stopped: the runner was closed");
    }

    @Override
    public RunOutcome await() throws InterruptedException {
        try {
            return outcome.get();
        } catch (ExecutionException e) {
            throw new IllegalStateException("run supervisor failed", e.getCause());
        }
    }

    @Override
    public Optional<RunOutcome> await(Duration timeout) throws InterruptedException {
        try {
            return Optional.of(outcome.get(timeout.toMillis(), TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
            return Optional.empty();
        } catch (ExecutionException e) {
            throw new IllegalStateException("run supervisor failed", e.getCause());
        }
    }

    @Override
    public Optional<Long> pid() {
        RunningProcess running = process;
        return running == null ? Optional.empty() : Optional.of(running.pid());
    }

    // --- supervisor ---

    private void supervise(RunningProcess running, Thread reader, Thread stderr, CanaryListener canary) {
        Optional<Integer> exit = Optional.empty();
        try {
            exit = waitCollectingDescendants(running);
            if (exit.isEmpty()) {
                abort(RunStatus.FAILED, "TIMEOUT", "claude ran longer than " + options.maxDuration());
                exit = Optional.of(running.waitFor());
            }
            exited = true;
            // claude is gone: whatever is left was left behind by the agent. Kill it now, so it can't hold the output
            // pipes open or touch work/ before the review files are copied
            killLeftovers(running);
            reader.join(Duration.ofSeconds(10));
            stderr.join(Duration.ofSeconds(5));
            synchronized (lock) {
                if (!initSeen) {
                    // No system/init, so no expansion poller was started
                    expansionDone.complete(null);
                }
            }
            try {
                // The poller ends promptly once claude has exited. The bound is only a guard: an unverified
                // expansion aborts the run
                expansionDone.get(options.expansionTimeout().toMillis() + 5000, TimeUnit.MILLISECONDS);
            } catch (ExecutionException | TimeoutException e) {
                // Decided in complete(): the expansion is unverified
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            abort(RunStatus.FAILED, "SUPERVISOR_FAILED", String.valueOf(e.getMessage()));
        } finally {
            canary.close();
            killLeftovers(running);
            closeTrace();
            complete(null, exit);
        }
    }

    /**
     * Waits for exit, recording every descendant seen along the way and its process group, so one that left the group
     * with its own {@code setsid} can still be killed. The deadline is monotonic.
     */
    private Optional<Integer> waitCollectingDescendants(RunningProcess running) throws InterruptedException {
        long deadline = nanos.getAsLong() + options.maxDuration().toNanos();
        while (true) {
            leftovers.observe(running.pid());
            if (nanos.getAsLong() - deadline >= 0) {
                return Optional.empty();
            }
            watchForStall();
            Optional<Integer> exit = running.waitFor(DESCENDANT_POLL);
            if (exit.isPresent()) {
                return exit;
            }
        }
    }

    /**
     * Notes a sleep since the last line, and stops a run that wrote nothing for the stall timeout of run time (JOB-2):
     * its connection is presumed dead, after a sleep or a network drop. The sleep itself never counts, since the
     * timeout is monotonic.
     */
    private void watchForStall() {
        if (sleeps.observe()) {
            synchronized (lock) {
                sleptSinceOutput = true;
            }
        }
        Duration silent = Duration.ofNanos(nanos.getAsLong() - lastOutputNanos);
        if (silent.compareTo(options.stallTimeout()) >= 0) {
            abort(
                    RunStatus.FAILED,
                    STALLED,
                    "claude wrote no output for " + silent.toMinutes() + " min of run time, its connection is"
                            + " presumed lost");
        }
    }

    /** SIGKILL to everything the run left behind ({@link Leftovers}), then closes the watchdog's pipe. */
    private void killLeftovers(RunningProcess running) {
        leftovers.kill(running.pid());
        try {
            running.stdin().close();
        } catch (IOException e) {
            // Closed already: the watchdog has had its end of file
        }
    }

    private void drainStderr(RunningProcess running) {
        Path log = runRoot.resolve("claude-stderr.log");
        try (InputStream in = running.stderr();
                OutputStream out = Files.newOutputStream(log, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            in.transferTo(out);
        } catch (IOException e) {
            // The stream closes when the process is killed
        }
    }

    private void closeTrace() {
        TraceWriter writer = trace;
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException e) {
                // Each line was written in full before it was indexed
            }
        }
    }

    private void complete(@Nullable Decision preset, Optional<Integer> exit) {
        Decision chosen;
        ResultEvent r;
        boolean sleptBeforeEnd;
        List<AssertionFailure> failuresCopy;
        List<CanaryHit> hitsCopy;
        Optional<String> session;
        double estimate;
        boolean sawInit;
        boolean verified;
        synchronized (lock) {
            if (preset != null && decision == null) {
                decision = preset;
            }
            finished = true;
            chosen = decision;
            r = result;
            failuresCopy = List.copyOf(failures);
            hitsCopy = List.copyOf(canaryHits);
            session = sessionId;
            estimate = cost.total();
            sawInit = initSeen;
            verified = expansionVerified;
            sleptBeforeEnd = sleptSinceOutput;
        }
        if (chosen == null) {
            chosen = undecided(r, exit, sawInit, verified);
        }
        chosen = byDowntime(chosen, r, sleptBeforeEnd || sleeps.observe());
        double reported = r == null ? 0 : r.totalCostUsd();
        List<Denial> denials = r == null
                ? List.of()
                : r.permissionDenials().stream().map(DenialClassifier::classify).toList();
        TraceWriter writer = trace;
        ReviewSnapshots.Result snapshot = snapshotReviews();
        safely(onDone);
        outcome.complete(new RunOutcome(
                chosen.status(),
                chosen.status() == RunStatus.SUCCEEDED ? Optional.empty() : Optional.of(chosen.code()),
                chosen.status() == RunStatus.SUCCEEDED ? Optional.empty() : Optional.of(chosen.message()),
                exit,
                r == null ? Optional.empty() : Optional.of(r.terminalReason()).filter(s -> !s.isEmpty()),
                r == null ? Optional.empty() : Optional.of(r.subtype()).filter(s -> !s.isEmpty()),
                reported,
                Math.max(0, reported - request.priorSessionCostUsd()),
                estimate,
                r == null ? Optional.empty() : Optional.of(r.usage()),
                r == null ? 0 : r.numTurns(),
                session,
                denials,
                hitsCopy,
                failuresCopy,
                tracePath,
                writer == null ? List.of() : writer.index(),
                snapshot.copies(),
                snapshot.skipped()));
    }

    /**
     * The outcome of a run nothing stopped. Without {@code system/init} none of the start-up assertions ran, and a
     * required expansion that was never verified proves nothing, so both abort whatever the result says (security
     * review of AI-4, A1).
     */
    private Decision undecided(@Nullable ResultEvent r, Optional<Integer> exit, boolean sawInit, boolean verified) {
        if (!sawInit && exit.isPresent() && ProcessGroups.cannotRun(exit.get(), stderrTail())) {
            // The wrapper could not execute claude (wave 3 review F4-6)
            return new Decision(RunStatus.FAILED, "LAUNCH_FAILED", stderrTail());
        }
        Optional<String> unchecked = uncheckedCode(sawInit, request.checksExpansion(), verified);
        if (unchecked.isEmpty()) {
            return fromResult(r, exit);
        }
        String message = unchecked.get().equals("NO_SYSTEM_INIT")
                ? "claude exited with " + exit.map(String::valueOf).orElse("no status")
                        + " without a system/init event, so no start-up assertion was checked. " + stderrTail()
                : "the skill expansion was required but never verified";
        return new Decision(RunStatus.ABORTED, unchecked.get(), message);
    }

    /**
     * Why a run that nothing stopped must still abort: {@code NO_SYSTEM_INIT} when the start-up assertions never
     * ran, {@code SKILL_EXPANSION_UNVERIFIED} when the expansion was required and not verified. Empty when the
     * result decides.
     */
    static Optional<String> uncheckedCode(boolean sawInit, boolean checksExpansion, boolean verified) {
        if (!sawInit) {
            return Optional.of("NO_SYSTEM_INIT");
        }
        if (checksExpansion && !verified) {
            return Optional.of("SKILL_EXPANSION_UNVERIFIED");
        }
        return Optional.empty();
    }

    /** Copies the regular files of {@code work/review}, without following links, into {@code control/}. */
    private ReviewSnapshots.Result snapshotReviews() {
        if (!(request.directory() instanceof RunDirectory review)) {
            // An ask writes no review file: what it does is in the ask sink
            return new ReviewSnapshots.Result(List.of(), List.of());
        }
        Path from = review.reviewsDir();
        Path to = request.directory().control().resolve("review-snapshot");
        try {
            return ReviewSnapshots.take(from, to, ReviewSnapshots.BeforeOpen.NONE);
        } catch (IOException e) {
            LoggerHolder.LOG.warn("Could not snapshot the review files of {}", from, e);
            return new ReviewSnapshots.Result(
                    List.of(), List.of(new RunOutcome.SkippedReview("*", "cannot list or copy: " + e.getMessage())));
        }
    }

    private static final class LoggerHolder {
        static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(RunExecution.class);
    }

    /** The runner's code for a run stopped because it wrote nothing for the stall timeout. */
    static final String STALLED = "STALLED";

    /** The failures a sleep or a network loss can cause: an error result, no result, a stall. */
    private static final Set<String> DOWNTIME_FAILURES = Set.of("CLAUDE_ERROR", "NO_RESULT", STALLED);

    /**
     * A failure the Mac's down time caused ends {@link RunStatus#INTERRUPTED} instead, so its session resumes (JOB-2):
     * {@code PAUSED_BY_SLEEP} when the Mac slept in the silence that led to it (before the result, or since the last
     * line for a run without one), otherwise {@code NETWORK_LOST} when its words name a lost connection or a failed
     * name lookup, or it stalled. A sleep followed by more output is not blamed: the run went on after the wake.
     */
    private Decision byDowntime(Decision chosen, @Nullable ResultEvent r, boolean sleptSinceLastLine) {
        if (chosen.status() != RunStatus.FAILED || !DOWNTIME_FAILURES.contains(chosen.code())) {
            return chosen;
        }
        boolean sleptBefore;
        synchronized (lock) {
            sleptBefore = (r != null && chosen.code().equals("CLAUDE_ERROR")) ? sleptBeforeResult : sleptSinceLastLine;
        }
        if (sleptBefore) {
            return new Decision(
                    RunStatus.INTERRUPTED,
                    "PAUSED_BY_SLEEP",
                    "the Mac slept " + sleeps.slept().toMinutes() + " min during the call, which then ended: "
                            + chosen.message() + ". The session resumes");
        }
        String words = (r == null ? "" : r.rawJson().path("result").asString("")) + "\n" + stderrTail();
        if (chosen.code().equals(STALLED) || NetworkFailures.matches(words)) {
            return new Decision(
                    RunStatus.INTERRUPTED,
                    "NETWORK_LOST",
                    "the network dropped during the call: " + chosen.message() + ". The session resumes");
        }
        return chosen;
    }

    private Decision fromResult(@Nullable ResultEvent r, Optional<Integer> exit) {
        int code = exit.orElse(-1);
        if (r == null) {
            return new Decision(
                    RunStatus.FAILED,
                    "NO_RESULT",
                    "claude exited with " + code + " without a result event. " + stderrTail());
        }
        if ("error_max_budget_usd".equals(r.subtype()) || "budget_exhausted".equals(r.terminalReason())) {
            return new Decision(
                    RunStatus.BUDGET_EXCEEDED,
                    "MAX_BUDGET",
                    "claude stopped at --max-budget-usd " + request.budgetUsd());
        }
        boolean isError = r.rawJson().path("is_error").asBoolean(false);
        if ("success".equals(r.subtype()) && code == 0 && !isError) {
            return new Decision(RunStatus.SUCCEEDED, "", "");
        }
        String detail = r.rawJson().path("result").asString("");
        return new Decision(
                RunStatus.FAILED,
                "CLAUDE_ERROR",
                "claude ended with " + r.subtype() + " (" + r.terminalReason() + "), exit " + code
                        + (detail.isEmpty() ? "" : ": " + detail));
    }

    private String stderrTail() {
        try {
            String text = Files.readString(runRoot.resolve("claude-stderr.log"), StandardCharsets.UTF_8);
            return text.length() <= 500
                    ? text.strip()
                    : text.substring(text.length() - 500).strip();
        } catch (IOException e) {
            return "";
        }
    }

    private static void safely(Runnable callback) {
        try {
            callback.run();
        } catch (RuntimeException e) {
            // Listener failures must not break the run
        }
    }
}
