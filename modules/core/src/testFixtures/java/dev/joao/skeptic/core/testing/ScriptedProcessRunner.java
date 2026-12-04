package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A {@link ProcessRunner} that answers from scripts instead of running anything. The first matching
 * script wins. An unmatched command fails like a command that is not installed. Every call is recorded.
 *
 * <pre>{@code
 * var runner = new ScriptedProcessRunner()
 *         .on(cmd("git", "rev-parse"), spec -> ProcessResult.ok("abc\n"));
 * }</pre>
 */
public final class ScriptedProcessRunner implements ProcessRunner {
    private final List<Script> scripts = new ArrayList<>();
    private final List<ProcessSpec> calls = new CopyOnWriteArrayList<>();

    private record Script(Predicate<ProcessSpec> matcher, Function<ProcessSpec, ProcessResult> answer) {}

    /** Matches a command whose arguments start with {@code prefix}. */
    public static Predicate<ProcessSpec> cmd(String... prefix) {
        List<String> p = List.of(prefix);
        return spec -> spec.command().size() >= p.size()
                && spec.command().subList(0, p.size()).equals(p);
    }

    public ScriptedProcessRunner on(Predicate<ProcessSpec> matcher, Function<ProcessSpec, ProcessResult> answer) {
        scripts.add(new Script(matcher, answer));
        return this;
    }

    public ScriptedProcessRunner on(Predicate<ProcessSpec> matcher, ProcessResult result) {
        return on(matcher, spec -> result);
    }

    public List<ProcessSpec> calls() {
        return List.copyOf(calls);
    }

    @Override
    public ProcessResult run(ProcessSpec spec) {
        calls.add(spec);
        ProcessResult baseResult = scripts.stream()
                .filter(s -> s.matcher().test(spec))
                .findFirst()
                .map(s -> s.answer().apply(spec))
                .orElseThrow(() -> new InfrastructureException(
                        "cannot run " + spec.executable() + ": no script for " + spec.command()));

        // Handle output redirection
        if (spec.stdoutFile().isPresent()) {
            try {
                java.nio.file.Files.write(spec.stdoutFile().get(), baseResult.stdout());
                return new ProcessResult(
                        baseResult.exitCode(),
                        new byte[0],
                        baseResult.stderr(),
                        baseResult.elapsed(),
                        baseResult.timedOut());
            } catch (java.io.IOException e) {
                throw new InfrastructureException(
                        "failed to write to " + spec.stdoutFile().get(), e);
            }
        }
        return baseResult;
    }

    /** Starts a process that has already finished with the scripted result. */
    @Override
    public RunningProcess start(ProcessSpec spec) {
        ProcessResult result = run(spec);
        return new FinishedProcess(result, spec);
    }

    private static final class FinishedProcess implements RunningProcess {
        private final ProcessResult result;
        private final ProcessSpec spec;
        private final java.io.ByteArrayOutputStream stdinCapture;
        private final InputStream stderr;
        private boolean alive;

        FinishedProcess(ProcessResult result, ProcessSpec spec) {
            this.result = result;
            this.spec = spec;
            this.stdinCapture = new java.io.ByteArrayOutputStream();
            this.alive = spec.command().getFirst().equals("sleep");
            this.stderr = new ByteArrayInputStream(result.stderr());
        }

        @Override
        public long pid() {
            return 4242;
        }

        @Override
        public java.io.OutputStream stdin() {
            return stdinCapture;
        }

        @Override
        public InputStream stdout() {
            // For "cat", return whatever was written to stdin
            if (spec.command().getFirst().equals("cat") && stdinCapture.size() > 0) {
                return new ByteArrayInputStream(stdinCapture.toByteArray());
            }
            return new ByteArrayInputStream(result.stdout());
        }

        @Override
        public InputStream stderr() {
            return stderr;
        }

        @Override
        public int waitFor() {
            alive = false;
            return result.exitCode();
        }

        @Override
        public Optional<Integer> waitFor(Duration timeout) {
            alive = false;
            return Optional.of(result.exitCode());
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public void terminate(Duration grace) {
            alive = false;
        }
    }
}
