package dev.joao.skeptic.app.api.preflight;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightCanary;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.ai.rundir.RunDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.RunDirectoryResult;
import dev.joao.skeptic.ai.rundir.RunSpec;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.PreflightGate;
import dev.joao.skeptic.ai.runner.PriceTable;
import dev.joao.skeptic.ai.runner.RunnerOptions;
import dev.joao.skeptic.core.git.BlameLine;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.git.LogEntry;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.process.ProcessRunner;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;

/**
 * Runs the pre-flight canary (DESIGN §7.4) from the app, so a fresh install or a CLI upgrade can open the gate that
 * review jobs wait on. One run at a time. The run directory is built by the review's own builder, so the settings
 * under test are the ones reviews use, under {@code <run-root>/preflight-<ulid>}, and deleted after the run (F6-3).
 *
 * <p>One canary, built once, starts its {@code claude} through {@link StoppableProcesses}, so {@link #close()} stops
 * it when the app stops, and its runner stops a run after {@link #MAX_DURATION}, not the review's three hours (F6-2).
 */
@Slf4j
public final class PreflightService implements AutoCloseable {
    /** {@code --max-budget-usd} of a canary run: it reads three files and runs one script. */
    static final BigDecimal BUDGET_USD = new BigDecimal("0.50");

    static final String EFFORT = "low";

    /** A canary run is stopped after this long. It reads three files and runs one script, in about a minute. */
    public static final Duration MAX_DURATION = Duration.ofMinutes(5);

    private static final CommitSha NO_COMMIT = CommitSha.of("0".repeat(40));

    /**
     * A usable {@code claude}, as the review handler runs it.
     *
     * @param ledger where results go, the one {@code gate} reads
     * @param runDirectories the review's run directory builder
     */
    public record Claude(
            ClaudeSettings settings, PreflightLedger ledger, PreflightGate gate, RunDirectoryBuilder runDirectories) {}

    private final Optional<Claude> claude;
    private final String unavailable;
    private final Path runRoot;
    private final Path skillDir;
    private final StoppableProcesses processes;
    private final Optional<PreflightCanary> canary;
    private final Clock clock;
    private final UlidGenerator ids;
    private final ReentrantLock running = new ReentrantLock();
    private volatile boolean closed;

    /**
     * @param claude empty when {@code claude} can't run, with {@code unavailable} saying why
     * @param runRoot where run directories go ({@code skeptic.run-root})
     * @param skillDir the user's {@code code-review} skill, copied into the run as for a review
     */
    public PreflightService(
            Optional<Claude> claude,
            String unavailable,
            Path runRoot,
            Path skillDir,
            ProcessRunner processes,
            Clock clock,
            UlidGenerator ids) {
        this(claude, unavailable, runRoot, skillDir, processes, clock, ids, MAX_DURATION);
    }

    /** A service whose canary runs are stopped after {@code maxDuration}, for tests. */
    PreflightService(
            Optional<Claude> claude,
            String unavailable,
            Path runRoot,
            Path skillDir,
            ProcessRunner processes,
            Clock clock,
            UlidGenerator ids,
            Duration maxDuration) {
        this.claude = claude;
        this.unavailable = unavailable;
        this.runRoot = runRoot;
        this.skillDir = skillDir;
        RunnerOptions defaults = RunnerOptions.defaults();
        this.processes = new StoppableProcesses(processes, defaults.terminateGrace());
        RunnerOptions options = new RunnerOptions(
                defaults.terminateGrace(), defaults.expansionTimeout(), maxDuration, PriceTable.defaults());
        this.canary = claude.map(c -> new PreflightCanary(this.processes, clock, c.settings(), options, c.ledger()));
        this.clock = clock;
        this.ids = ids;
    }

    /** What a request to run the canary came to. */
    public sealed interface Outcome {
        /** The canary ran and its result is in the ledger. */
        record Ran(PreflightResult result) implements Outcome {}

        /**
         * The canary was stopped before its end (Skeptic stopping, its time limit) with no escape seen: the result
         * proves nothing and is not in the ledger, so the gate is as it was and the canary runs again at the next
         * start (F10-1).
         */
        record Stopped(PreflightResult result) implements Outcome {}

        /** Nothing ran: {@code claude} is missing, the run directory could not be built, or the app is stopping. */
        record Unavailable(String reason) implements Outcome {}

        /** Another canary run is in progress. */
        record Busy() implements Outcome {}
    }

    /** Why reviews are refused now, or empty if the gate is open (or there is no {@code claude} to ask). */
    public Optional<String> refusal() {
        return claude.flatMap(c -> c.gate().refusal());
    }

    /**
     * Why the canary should run at start-up: the ledger has no result at all for the installed CLI version and the
     * pre-flight key. Empty when it has one, passed or failed, so a failing sandbox doesn't cost a paid run at every
     * start (F6-3), and when there is no {@code claude} or its version can't be read, since the canary would then
     * fail without a run.
     */
    public Optional<String> firstRunReason() {
        if (claude.isEmpty()) {
            return Optional.empty();
        }
        ClaudeSettings settings = claude.get().settings();
        Optional<String> version = CliIdentity.cliVersion(processes, settings.claudeExecutable(), settings.home());
        if (version.isEmpty()) {
            return Optional.empty();
        }
        String key = CliIdentity.settingsTemplateHash();
        try {
            if (claude.get().ledger().latest(version.get(), key).isPresent()) {
                return Optional.empty();
            }
        } catch (IOException e) {
            log.warn("Cannot read the pre-flight ledger", e);
            return Optional.empty();
        }
        return Optional.of(
                "no pre-flight result for claude " + version.get() + " and pre-flight key " + key.substring(0, 12));
    }

    /** Runs the canary and records the result in the ledger the review gate reads. */
    public Outcome run() throws IOException, InterruptedException {
        if (claude.isEmpty() || canary.isEmpty()) {
            return new Outcome.Unavailable(unavailable);
        }
        if (!running.tryLock()) {
            return new Outcome.Busy();
        }
        try {
            if (closed) {
                return new Outcome.Unavailable("Skeptic is stopping");
            }
            Path root =
                    runRoot.resolve("preflight-" + ids.next()).toAbsolutePath().normalize();
            try {
                return runIn(claude.get(), canary.get(), root);
            } finally {
                // Nothing in it is needed once the result is in the ledger (F6-3)
                RunDirectories.delete(root);
            }
        } finally {
            running.unlock();
        }
    }

    private Outcome runIn(Claude c, PreflightCanary canary, Path root) throws IOException, InterruptedException {
        RunSpec spec = new RunSpec(
                PrNumber.of(1),
                NO_COMMIT,
                NO_COMMIT,
                root,
                skillDir.toAbsolutePath().normalize(),
                // The canary makes no MCP call. The run directory still gets the review's mcp.json shape
                "http://127.0.0.1:9/mcp",
                "pre-flight-canary-has-no-mcp-token",
                Set.of("core"),
                "",
                EFFORT);
        RunDirectoryResult built = c.runDirectories().build(spec, NoGit.INSTANCE, clock);
        if (built instanceof RunDirectoryResult.Invalid invalid) {
            return new Outcome.Unavailable(
                    "the canary's run directory is invalid: " + String.join("; ", invalid.reasons()));
        }
        PreflightCanary.Ran ran = canary.run(
                ((RunDirectoryResult.Valid) built).directory(), PreflightCanary.DEFAULT_MODEL, EFFORT, BUDGET_USD);
        return ran.recorded() ? new Outcome.Ran(ran.result()) : new Outcome.Stopped(ran.result());
    }

    /**
     * Stops a running canary's {@code claude} and refuses new runs, for the app to call when it stops (F6-2). A run
     * in progress ends {@link Outcome.Stopped}, with nothing recorded (F10-1). Calling it again does nothing more.
     */
    @Override
    public void close() {
        closed = true;
        // The runner first, so the run ends RUNNER_CLOSED and its leftover sweep still has a process runner (F10-2)
        canary.ifPresent(PreflightCanary::close);
        processes.close();
    }

    /** A repository with nothing in it: the canary's run directory has no project {@code CLAUDE.md} to read. */
    private enum NoGit implements GitObjects {
        INSTANCE;

        @Override
        public Optional<byte[]> blob(CommitSha commit, RepoPath path) {
            return Optional.empty();
        }

        @Override
        public Optional<CommitSha> resolve(String ref) {
            return Optional.empty();
        }

        @Override
        public Optional<CommitSha> mergeBase(CommitSha a, CommitSha b) {
            return Optional.empty();
        }

        @Override
        public List<RepoPath> files(CommitSha commit, String glob) {
            return List.of();
        }

        @Override
        public boolean isAncestor(CommitSha ancestor, CommitSha descendant) {
            return false;
        }

        @Override
        public List<GrepMatch> grep(CommitSha commit, String pattern, String pathGlob, int limit) {
            return List.of();
        }

        @Override
        public List<LogEntry> log(CommitSha commit, RepoPath path, int limit) {
            return List.of();
        }

        @Override
        public List<BlameLine> blame(CommitSha commit, RepoPath path, LineRange lines) {
            return List.of();
        }
    }
}
