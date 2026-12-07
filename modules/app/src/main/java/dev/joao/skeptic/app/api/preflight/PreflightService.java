package dev.joao.skeptic.app.api.preflight;

import dev.joao.skeptic.ai.canary.PreflightCanary;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.rundir.RunDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.RunDirectoryResult;
import dev.joao.skeptic.ai.rundir.RunSpec;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.PreflightGate;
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
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Runs the pre-flight canary (DESIGN §7.4) from the app, so a fresh install or a CLI upgrade can open the gate that
 * review jobs wait on. One run at a time. The run directory is built by the review's own builder, so the settings
 * under test are the ones reviews use, under {@code <run-root>/preflight-<ulid>}.
 */
public final class PreflightService {
    /** {@code --max-budget-usd} of a canary run: it reads three files and runs one script. */
    static final BigDecimal BUDGET_USD = new BigDecimal("0.50");

    static final String EFFORT = "low";

    private static final CommitSha NO_COMMIT = CommitSha.of("0".repeat(40));

    /**
     * A usable {@code claude}, as the review handler runs it.
     *
     * @param ledger where results go, the one {@code gate} reads
     * @param runDirectories the review's run directory builder
     */
    public record Claude(
            ClaudeSettings settings,
            RunnerOptions options,
            PreflightLedger ledger,
            PreflightGate gate,
            RunDirectoryBuilder runDirectories) {}

    private final Optional<Claude> claude;
    private final String unavailable;
    private final Path runRoot;
    private final Path skillDir;
    private final ProcessRunner processes;
    private final Clock clock;
    private final UlidGenerator ids;
    private final ReentrantLock running = new ReentrantLock();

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
        this.claude = claude;
        this.unavailable = unavailable;
        this.runRoot = runRoot;
        this.skillDir = skillDir;
        this.processes = processes;
        this.clock = clock;
        this.ids = ids;
    }

    /** What a request to run the canary came to. */
    public sealed interface Outcome {
        /** The canary ran and its result is in the ledger. */
        record Ran(PreflightResult result) implements Outcome {}

        /** Nothing ran: {@code claude} is missing, or the run directory could not be built. */
        record Unavailable(String reason) implements Outcome {}

        /** Another canary run is in progress. */
        record Busy() implements Outcome {}
    }

    /** Why reviews are refused now, or empty if the gate is open (or there is no {@code claude} to ask). */
    public Optional<String> refusal() {
        return claude.flatMap(c -> c.gate().refusal());
    }

    /** Runs the canary and records the result in the ledger the review gate reads. */
    public Outcome run() throws IOException, InterruptedException {
        if (claude.isEmpty()) {
            return new Outcome.Unavailable(unavailable);
        }
        if (!running.tryLock()) {
            return new Outcome.Busy();
        }
        try {
            Claude c = claude.get();
            Path root =
                    runRoot.resolve("preflight-" + ids.next()).toAbsolutePath().normalize();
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
            PreflightCanary canary = new PreflightCanary(processes, clock, c.settings(), c.options(), c.ledger());
            return new Outcome.Ran(canary.run(
                    ((RunDirectoryResult.Valid) built).directory(), PreflightCanary.DEFAULT_MODEL, EFFORT, BUDGET_USD));
        } finally {
            running.unlock();
        }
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
