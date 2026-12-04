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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/**
 * Runs skill scripts ({@code pr_context.sh}, {@code rebase_check.sh}) from the user's
 * original skill directory, with the recorder bin directory first on PATH.
 */
public final class SkillScriptRunner {

    private static final Duration POLL = Duration.ofMillis(100);
    private static final Duration GRACE = Duration.ofSeconds(2);
    /** Largest stdout or stderr kept from one script run, 16 MiB. Real output is a few hundred KB. */
    static final long MAX_OUTPUT_BYTES = 16L * 1024 * 1024;

    private final Path skillScriptsDir;
    private final Path repoDir;
    private final Path recorderBinDir;
    private final ProcessRunner processRunner;
    private final BooleanSupplier cancelled;

    public SkillScriptRunner(
            Path skillScriptsDir,
            Path repoDir,
            Path recorderBinDir,
            ProcessRunner processRunner,
            BooleanSupplier cancelled) {
        this.skillScriptsDir = skillScriptsDir;
        this.repoDir = repoDir;
        this.recorderBinDir = recorderBinDir;
        this.processRunner = processRunner;
        this.cancelled = cancelled;
    }

    /**
     * Runs {@code pr_context.sh <PR> --markdown} or {@code pr_context.sh <PR> --json --linear}.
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
     * Runs {@code rebase_check.sh <PR> --old-base SHA --old-head SHA --new-base SHA --new-head SHA}.
     *
     * @param pr PR number
     * @param oldBase old merge-base
     * @param oldHead old head
     * @param newBase new merge-base
     * @param newHead new head
     * @return stdout from the script
     */
    public String runRebaseCheck(
            PrNumber pr, CommitSha oldBase, CommitSha oldHead, CommitSha newBase, CommitSha newHead) {
        List<String> args = List.of(
                skillScriptsDir.resolve("rebase_check.sh").toString(),
                String.valueOf(pr.value()),
                "--old-base",
                oldBase.hex(),
                "--old-head",
                oldHead.hex(),
                "--new-base",
                newBase.hex(),
                "--new-head",
                newHead.hex(),
                "--no-fetch");

        ProcessResult result = runWithRecorder(args, Duration.ofMinutes(2));

        if (result.exitCode() > 1) {
            throw new InfrastructureException("rebase_check.sh failed: " + result.stderrText());
        }

        return result.stdoutText();
    }

    private ProcessResult runWithRecorder(List<String> command, Duration timeout) {
        Map<String, String> env = new HashMap<>();

        // Recorder bin dir first on PATH
        String originalPath = System.getenv("PATH");
        env.put("PATH", recorderBinDir + ":" + originalPath);

        // Ignore the user's global git config
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");

        ProcessSpec spec =
                ProcessSpec.of(command).in(repoDir).env(env).timeout(timeout).build();
        RunningProcess process = processRunner.start(spec);
        CompletableFuture<byte[]> stdout = drain(process.stdout());
        CompletableFuture<byte[]> stderr = drain(process.stderr());
        try {
            process.stdin().close();
            long deadline = System.nanoTime() + timeout.toNanos();
            while (true) {
                Optional<Integer> exit = process.waitFor(POLL);
                if (exit.isPresent()) {
                    return new ProcessResult(exit.get(), join(stdout), join(stderr), Duration.ZERO, false);
                }
                if (cancelled.getAsBoolean()) {
                    process.terminate(GRACE);
                    throw new CancellationException("cancelled while running " + command.get(0));
                }
                if (System.nanoTime() - deadline > 0) {
                    process.terminate(GRACE);
                    throw new InfrastructureException(command.get(0) + " timed out after " + timeout);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            terminateQuietly(process);
            throw new CancellationException("interrupted while running " + command.get(0));
        } catch (IOException e) {
            terminateQuietly(process);
            throw new InfrastructureException("cannot run " + command.get(0), e);
        }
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
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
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
