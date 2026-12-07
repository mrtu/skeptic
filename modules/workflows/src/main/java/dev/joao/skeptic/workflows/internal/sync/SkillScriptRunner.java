package dev.joao.skeptic.workflows.internal.sync;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Runs skill scripts ({@code pr_context.sh}, {@code rebase_check.sh}) from the user's original skill directory, in
 * the {@link RecordingClone} (no working tree), with the environment from {@link ScriptEnvironment} (recorders first
 * on {@code PATH}).
 */
public final class SkillScriptRunner {

    private static final Duration POLL = Duration.ofMillis(100);
    private static final Duration GRACE = Duration.ofSeconds(2);
    /** Largest stdout or stderr kept from one script run, 16 MiB. Real output is a few hundred KB. */
    static final long MAX_OUTPUT_BYTES = 16L * 1024 * 1024;

    private final Path skillScriptsDir;
    private final Path repoDir;
    private final Map<String, String> environment;
    private final ProcessRunner processRunner;
    private final BooleanSupplier cancelled;

    public SkillScriptRunner(
            Path skillScriptsDir,
            Path repoDir,
            Map<String, String> environment,
            ProcessRunner processRunner,
            BooleanSupplier cancelled) {
        this.skillScriptsDir = skillScriptsDir;
        this.repoDir = repoDir;
        this.environment = Map.copyOf(environment);
        this.processRunner = processRunner;
        this.cancelled = cancelled;
    }

    /**
     * Runs {@code pr_context.sh <PR> --no-fetch --markdown} or {@code pr_context.sh <PR> --no-fetch --json --linear}.
     * {@code --no-fetch} changes only the script's git calls, never its {@code gh} calls, so the records match the
     * agent's {@code pr_context.sh <PR> --markdown}.
     *
     * @param pr PR number
     * @param jsonMode if true, run with {@code --json --linear}, otherwise {@code --markdown}
     * @return stdout from the script
     */
    public String runPrContext(PrNumber pr, boolean jsonMode) {
        List<String> args = new ArrayList<>();
        args.add(skillScriptsDir.resolve("pr_context.sh").toString());
        args.add(String.valueOf(pr.value()));
        args.add("--no-fetch");

        if (jsonMode) {
            args.add("--json");
            args.add("--linear");
        } else {
            args.add("--markdown");
        }

        ProcessResult result = runWithRecorder(args, Duration.ofMinutes(5));

        if (!result.succeeded()) {
            throw new InfrastructureException("pr_context.sh failed: " + result.stderrText());
        }

        return result.stdoutText();
    }

    /**
     * Runs {@code rebase_check.sh <PR> --old-base SHA --old-head SHA}, exactly as {@code SKILL.md} tells the agent to
     * on a re-review, so every {@code gh} call of the agent's own invocation is recorded (W2).
     *
     * @param pr PR number
     * @param oldBase the {@code Base SHA} row of the previous review
     * @param oldHead the {@code Reviewed at head} row of the previous review
     * @return what the script found. Its {@code gh} calls are recorded whatever it found
     * @throws InfrastructureException for any exit status other than 0, 1 and 2
     */
    public RebaseCheck runRebaseCheck(PrNumber pr, CommitSha oldBase, CommitSha oldHead) {
        ProcessResult result =
                runWithRecorder(rebaseCheckCommand(skillScriptsDir, pr, oldBase, oldHead), Duration.ofMinutes(2));
        return switch (result.exitCode()) {
            case 0 -> RebaseCheck.IDENTICAL_OR_REBASE;
            case 1 -> RebaseCheck.SUBSTANTIVE;
            // The previous head or base is not in the clone: a SHA GitHub no longer serves, or a wrong one in the
            // review file. The agent's own run gets the same answer, so it is recorded, not a failure (F2-1)
            case 2 -> RebaseCheck.UNREACHABLE;
            default ->
                throw new InfrastructureException(
                        "rebase_check.sh failed with exit " + result.exitCode() + ": " + result.stderrText());
        };
    }

    /** The exit status of {@code rebase_check.sh}: 0, 1 or 2. */
    public enum RebaseCheck {
        IDENTICAL_OR_REBASE,
        SUBSTANTIVE,
        UNREACHABLE
    }

    /** The agent's invocation from {@code SKILL.md}, "Establish provenance before reviewing". */
    public static List<String> rebaseCheckCommand(Path scripts, PrNumber pr, CommitSha oldBase, CommitSha oldHead) {
        return List.of(
                scripts.resolve("rebase_check.sh").toString(),
                String.valueOf(pr.value()),
                "--old-base",
                oldBase.hex(),
                "--old-head",
                oldHead.hex());
    }

    private ProcessResult runWithRecorder(List<String> command, Duration timeout) {
        // Never next to PR content (W1)
        RecordingClone.requireNoWorkingTree(repoDir);
        ProcessSpec spec = ProcessSpec.of(command)
                .in(repoDir)
                .env(environment)
                .cleanEnvironment()
                .timeout(timeout)
                .build();
        RunningProcess process = processRunner.start(spec);
        CompletableFuture<byte[]> stdout = drain(process.stdout());
        CompletableFuture<byte[]> stderr = drain(process.stderr());
        CompletableFuture<Void> output = CompletableFuture.allOf(stdout, stderr);
        long deadline = System.nanoTime() + timeout.toNanos();
        try {
            process.stdin().close();
            Optional<Integer> exit = Optional.empty();
            while (exit.isEmpty()) {
                exit = process.waitFor(POLL);
                if (exit.isEmpty()) {
                    stopIfCancelledOrLate(process, command, timeout, deadline);
                }
            }
            // A background child still holding stdout or stderr must not hang the stage once the script exited (W7)
            while (!awaitOutput(output)) {
                stopIfCancelledOrLate(process, command, timeout, deadline);
            }
            return new ProcessResult(exit.get(), join(stdout), join(stderr), Duration.ZERO, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop(process);
            throw new CancellationException("interrupted while running " + command.get(0));
        } catch (IOException e) {
            stop(process);
            throw new InfrastructureException("cannot run " + command.get(0), e);
        }
    }

    private static boolean awaitOutput(CompletableFuture<Void> output) throws InterruptedException {
        try {
            output.get(POLL.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        } catch (ExecutionException e) {
            // Reported by join below
            return true;
        }
    }

    private void stopIfCancelledOrLate(RunningProcess process, List<String> command, Duration timeout, long deadline) {
        if (cancelled.getAsBoolean()) {
            stop(process);
            throw new CancellationException("cancelled while running " + command.get(0));
        }
        if (System.nanoTime() - deadline > 0) {
            stop(process);
            throw new InfrastructureException(command.get(0) + " timed out after " + timeout);
        }
    }

    /**
     * Terminates the script's process tree (a no-op once it exited) and stops reading its output, so an orphan
     * holding the pipes cannot keep the stage waiting.
     */
    private static void stop(RunningProcess process) {
        terminateQuietly(process);
        closeQuietly(process.stdout());
        closeQuietly(process.stderr());
    }

    /** Reads a stream to the end, keeping at most {@link #MAX_OUTPUT_BYTES}. Fails when there was more. */
    private static CompletableFuture<byte[]> drain(InputStream in) {
        return CompletableFuture.supplyAsync(() -> {
            try (in) {
                java.io.ByteArrayOutputStream kept = new java.io.ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                long total = 0;
                int read;
                while ((read = in.read(chunk)) != -1) {
                    int room = (int) Math.max(0, Math.min(read, MAX_OUTPUT_BYTES - total));
                    kept.write(chunk, 0, room);
                    total += read;
                }
                if (total > MAX_OUTPUT_BYTES) {
                    throw new InfrastructureException(
                            "skill script printed " + total + " bytes, over the " + MAX_OUTPUT_BYTES + " byte limit");
                }
                return kept.toByteArray();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static byte[] join(CompletableFuture<byte[]> output) {
        try {
            return output.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException e) {
            // Best effort: the reader may have closed it already
        }
    }

    private static void terminateQuietly(RunningProcess process) {
        try {
            process.terminate(GRACE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
