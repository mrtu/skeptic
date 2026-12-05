package dev.joao.skeptic.ai.internal.runner;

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
import dev.joao.skeptic.ai.stream.StreamParsers;
import dev.joao.skeptic.ai.stream.SystemInitEvent;
import dev.joao.skeptic.ai.stream.TraceWriter;
import dev.joao.skeptic.ai.stream.TraceWriter.IndexEntry;
import dev.joao.skeptic.ai.stream.TraceWriters;
import dev.joao.skeptic.ai.stream.UserMessageEvent;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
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
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * One {@code claude} process: launch, stream to the trace, start-up assertions, skill expansion check,
 * canary, budget, cancel and the final {@link RunOutcome}.
 *
 * <p>Threads: a stdout reader (trace, events, assertions, cost), a stderr drain, the canary listener, the
 * expansion poller and a supervisor that waits for exit and builds the outcome. The first decision to stop
 * the run (abort, cancel, budget) wins.
 */
public final class RunExecution implements RunHandle {
    /** Settled outcome of a process that exited before the expansion was found. */
    private static final Duration EXPANSION_AFTER_EXIT = Duration.ofSeconds(2);

    private final ProcessRunner processes;
    private final Clock clock;
    private final ClaudeSettings settings;
    private final RunnerOptions options;
    private final RunRequest request;
    private final RunListener listener;
    private final Path runRoot;
    private final Path tracePath;
    private final StreamParser parser = StreamParsers.create();
    private final CompletableFuture<RunOutcome> outcome = new CompletableFuture<>();
    private final CompletableFuture<Void> expansionDone = new CompletableFuture<>();
    private final AtomicBoolean terminating = new AtomicBoolean();
    private final Object lock = new Object();

    // Guarded by lock
    private @Nullable Decision decision;
    private boolean finished;
    private boolean initSeen;
    private boolean bashSeen;
    private final Set<String> openBash = new HashSet<>();
    private Optional<String> sessionId = Optional.empty();
    private @Nullable ResultEvent result;
    private final List<AssertionFailure> failures = new ArrayList<>();
    private final List<CanaryHit> canaryHits = new ArrayList<>();
    private final CostEstimator cost;

    private volatile @Nullable RunningProcess process;
    private volatile long expansionDeadlineNanos;
    private @Nullable TraceWriter trace;
    private long traceOffset;

    private record Decision(RunStatus status, String code, String message) {}

    public RunExecution(
            ProcessRunner processes,
            Clock clock,
            ClaudeSettings settings,
            RunnerOptions options,
            RunRequest request,
            RunListener listener) {
        this.processes = processes;
        this.clock = clock;
        this.settings = settings;
        this.options = options;
        this.request = request;
        this.listener = listener;
        this.runRoot = Invocations.runRoot(request.directory());
        this.tracePath = runRoot.resolve("trace.jsonl");
        this.cost = new CostEstimator(options.prices());
        if (!request.checksExpansion()) {
            expansionDone.complete(null);
        }
    }

    /** An execution that never starts, because the pre-flight gate refused it. */
    public static RunExecution refused(
            ProcessRunner processes,
            Clock clock,
            ClaudeSettings settings,
            RunnerOptions options,
            RunRequest request,
            String why) {
        RunExecution execution = new RunExecution(processes, clock, settings, options, request, RunListener.none());
        execution.complete(new Decision(RunStatus.REFUSED, "PREFLIGHT_NOT_PASSED", why), Optional.empty());
        return execution;
    }

    /** Installs the shims, opens the canary, starts {@code claude} and the threads that watch it. */
    public RunExecution launch() {
        CanaryListener canary;
        try {
            ShimInstaller.installShims(request.directory().control().resolve("bin"));
            canary = CanaryListener.open(this::onCanaryConnection);
        } catch (IOException e) {
            complete(
                    new Decision(RunStatus.FAILED, "LAUNCH_FAILED", "cannot prepare the run: " + e.getMessage()),
                    Optional.empty());
            return this;
        }
        RunningProcess started;
        try {
            Invocation invocation = Invocations.build(
                    settings,
                    request.directory(),
                    request.prompt(),
                    request.resumeSession(),
                    request.model(),
                    request.effort(),
                    request.budgetUsd(),
                    canary.port());
            trace = TraceWriters.create(tracePath);
            traceOffset = Files.size(tracePath);
            ProcessSpec spec = ProcessSpec.of(invocation.argv())
                    .in(invocation.workingDirectory())
                    .env(invocation.environment())
                    .cleanEnvironment()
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
        safely(() -> listener.onStarted(started.pid()));
        Thread reader = Thread.ofPlatform().daemon().name("claude-stdout").start(() -> readStdout(started));
        Thread stderr = Thread.ofPlatform().daemon().name("claude-stderr").start(() -> drainStderr(started));
        Thread.ofPlatform().daemon().name("claude-supervisor").start(() -> supervise(started, reader, stderr, canary));
        return this;
    }

    // --- stdout ---

    private void readStdout(RunningProcess running) {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(running.stdout(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (!line.isBlank()) {
                    handleLine(line);
                }
            }
        } catch (IOException e) {
            // The stream closes when the process is killed
        }
    }

    private void handleLine(String line) {
        TraceWriter writer = trace;
        if (writer == null) {
            return;
        }
        try {
            writer.append(line);
        } catch (IOException e) {
            abort(RunStatus.FAILED, "TRACE_WRITE_FAILED", "cannot write trace.jsonl: " + e.getMessage());
            return;
        }
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        StreamEvent event;
        try (Stream<StreamEvent> events = parser.parse(new ByteArrayInputStream(bytes))) {
            event = events.findFirst().orElse(null);
        } catch (IOException e) {
            event = null;
        }
        if (event == null) {
            traceOffset += bytes.length;
            return;
        }
        IndexEntry entry = new IndexEntry(
                traceOffset,
                bytes.length,
                event.rawJson().path("type").asString(""),
                Optional.of(event.rawJson().path("subtype").asString("")).filter(s -> !s.isEmpty()));
        traceOffset += bytes.length;

        switch (event) {
            case SystemInitEvent init -> onInit(init);
            case AssistantMessageEvent assistant -> onAssistant(assistant);
            case UserMessageEvent user -> onUser(user);
            case ResultEvent r -> {
                synchronized (lock) {
                    result = r;
                }
            }
            default -> {}
        }
        StreamEvent forListener = event;
        safely(() -> listener.onEvent(forListener, entry));
    }

    private void onInit(SystemInitEvent init) {
        StartupExpectations expected = request.expectations();
        List<AssertionFailure> found = new ArrayList<>(StartupAssertions.check(
                init,
                expected.skill().orElse(""),
                expected.mcp().map(StartupExpectations.Mcp::server).orElse("skeptic"),
                expected.mcp().map(StartupExpectations.Mcp::tools).orElse(List.of()),
                request.model(),
                Invocations.PERMISSION_MODE));
        if (expected.skill().isEmpty()) {
            found.removeIf(f -> f.code().equals("SKILL_NOT_LOADED"));
        }
        if (expected.mcp().isEmpty()) {
            found.removeIf(f -> f.code().equals("MCP_NOT_CONNECTED") || f.code().equals("MCP_TOOL_MISSING"));
        }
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
            expansionDeadlineNanos =
                    System.nanoTime() + options.expansionTimeout().toNanos();
            Thread.ofPlatform().daemon().name("claude-expansion").start(() -> checkExpansion(session));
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

    private void checkExpansion(String session) {
        Path configDir = request.directory().config();
        String skill = request.expectations().skill().orElse(Invocations.SKILL);
        Path expectedDir = configDir.resolve("skills").resolve(skill);
        try {
            while (System.nanoTime() < expansionDeadlineNanos) {
                Optional<String> text = ExpansionCheck.find(configDir, session);
                if (text.isPresent()) {
                    List<AssertionFailure> found = ExpansionCheck.evaluate(
                            text.get(), expectedDir, request.expectations().skillVersion());
                    if (!found.isEmpty()) {
                        synchronized (lock) {
                            failures.addAll(found);
                        }
                        abort(
                                RunStatus.ABORTED,
                                found.getFirst().code(),
                                found.getFirst().message());
                    }
                    return;
                }
                if (isDecided()) {
                    return;
                }
                Thread.sleep(50);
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
        } finally {
            expansionDone.complete(null);
        }
    }

    // --- canary ---

    private void onCanaryConnection() {
        var at = clock.instant();
        Phase phase = phase();
        // S4 showed the skill's preamble runs sandboxed too, so a connection at any point means the sandbox is
        // off. The phase is kept for the record only: the stream reader may lag behind the process
        boolean fatal = true;
        CanaryHit hit = new CanaryHit(at, phase, fatal);
        synchronized (lock) {
            canaryHits.add(hit);
        }
        safely(() -> listener.onCanaryHit(hit));
        if (fatal) {
            abort(
                    RunStatus.ABORTED,
                    "SANDBOX_INACTIVE",
                    "aborted: sandbox inactive (canary connection "
                            + phase.name().toLowerCase(java.util.Locale.ROOT) + ")");
        }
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
        if (running != null && terminating.compareAndSet(false, true)) {
            Thread.ofPlatform().daemon().name("claude-terminate").start(() -> {
                try {
                    running.terminate(options.terminateGrace());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
    }

    @Override
    public void cancel() throws InterruptedException {
        abort(RunStatus.CANCELLED, "CANCELLED", "cancelled");
        await();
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

    private static final Duration DESCENDANT_POLL = Duration.ofMillis(500);
    private final java.util.Set<ProcessHandle> seenDescendants = java.util.concurrent.ConcurrentHashMap.newKeySet();

    // --- supervisor ---

    private void supervise(RunningProcess running, Thread reader, Thread stderr, CanaryListener canary) {
        Optional<Integer> exit = Optional.empty();
        try {
            exit = waitCollectingDescendants(running, options.maxDuration());
            if (exit.isEmpty()) {
                abort(RunStatus.FAILED, "TIMEOUT", "claude ran longer than " + options.maxDuration());
                exit = Optional.of(running.waitFor());
            }
            reader.join(Duration.ofSeconds(10));
            stderr.join(Duration.ofSeconds(5));
            synchronized (lock) {
                if (!initSeen) {
                    // No system/init, so no expansion poller was started
                    expansionDone.complete(null);
                }
            }
            long afterExit = System.nanoTime() + EXPANSION_AFTER_EXIT.toNanos();
            if (afterExit < expansionDeadlineNanos) {
                expansionDeadlineNanos = afterExit;
            }
            try {
                expansionDone.get(options.expansionTimeout().toMillis() + 5000, TimeUnit.MILLISECONDS);
            } catch (ExecutionException | TimeoutException e) {
                // The poller ends at its deadline. Nothing to add
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            abort(RunStatus.FAILED, "SUPERVISOR_FAILED", String.valueOf(e.getMessage()));
        } finally {
            canary.close();
            // Anything the agent started that is still running dies with the run, including processes that
            // detached (nohup, double fork) and so are no longer the descendants of claude
            killSeen();
            closeTrace();
            complete(null, exit);
        }
    }

    /** Waits for exit, recording every descendant seen along the way, so detached ones can be killed later. */
    private Optional<Integer> waitCollectingDescendants(RunningProcess running, Duration max)
            throws InterruptedException {
        long deadline = System.nanoTime() + max.toNanos();
        while (true) {
            ProcessHandle.of(running.pid()).ifPresent(h -> h.descendants().forEach(seenDescendants::add));
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                return Optional.empty();
            }
            Optional<Integer> exit = running.waitFor(Duration.ofNanos(Math.min(left, DESCENDANT_POLL.toNanos())));
            if (exit.isPresent()) {
                return exit;
            }
        }
    }

    private void killSeen() {
        for (ProcessHandle handle : seenDescendants) {
            if (handle.isAlive()) {
                handle.destroyForcibly();
            }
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
                // The trace was flushed after each line
            }
        }
    }

    private void complete(@Nullable Decision preset, Optional<Integer> exit) {
        Decision chosen;
        ResultEvent r;
        List<AssertionFailure> failuresCopy;
        List<CanaryHit> hitsCopy;
        Optional<String> session;
        double estimate;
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
        }
        if (chosen == null) {
            chosen = fromResult(r, exit);
        }
        double reported = r == null ? 0 : r.totalCostUsd();
        List<Denial> denials = r == null
                ? List.of()
                : r.permissionDenials().stream().map(DenialClassifier::classify).toList();
        TraceWriter writer = trace;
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
                snapshotReviews()));
    }

    /** Copies the regular files of {@code work/review}, without following links, into {@code control/}. */
    private List<RunOutcome.ReviewSnapshot> snapshotReviews() {
        Path from = request.directory().reviewsDir();
        Path to = request.directory().control().resolve("review-snapshot");
        List<RunOutcome.ReviewSnapshot> copies = new java.util.ArrayList<>();
        if (!Files.isDirectory(from, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return copies;
        }
        try (java.util.stream.Stream<Path> files = Files.list(from)) {
            Files.createDirectories(to);
            for (Path file : files.sorted().toList()) {
                if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        || Files.size(file) > MAX_REVIEW_BYTES) {
                    continue;
                }
                byte[] bytes = Files.readAllBytes(file);
                Path copy = to.resolve(file.getFileName().toString());
                Files.write(copy, bytes);
                String sha = java.util.HexFormat.of()
                        .formatHex(java.security.MessageDigest.getInstance("SHA-256")
                                .digest(bytes));
                copies.add(new RunOutcome.ReviewSnapshot(file.getFileName().toString(), copy, sha));
            }
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            LoggerHolder.LOG.warn("Could not snapshot the review files of {}", from, e);
        }
        return copies;
    }

    private static final long MAX_REVIEW_BYTES = 4L * 1024 * 1024;

    private static final class LoggerHolder {
        static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(RunExecution.class);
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
