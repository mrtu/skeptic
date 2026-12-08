package dev.joao.skeptic.git.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.git.GrepFailedException;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link RealGitObjects#grep} against a fake {@code git grep} whose output never ends, so reading past the limit
 * would never return.
 */
class RealGitObjectsGrepTest {
    private static final CommitSha COMMIT = CommitSha.of("a".repeat(40));

    @TempDir
    Path dir;

    /** A started process whose stdout repeats one record forever, counting the bytes read and the terminations. */
    private static final class Endless implements RunningProcess {
        final AtomicLong read = new AtomicLong();
        final AtomicLong terminations = new AtomicLong();
        private final byte[] record;
        private volatile boolean alive = true;

        Endless(String record) {
            this.record = record.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public long pid() {
            return 1;
        }

        @Override
        public OutputStream stdin() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public InputStream stdout() {
            return new InputStream() {
                private long position;

                @Override
                public int read() {
                    read.incrementAndGet();
                    return record[(int) (position++ % record.length)] & 0xff;
                }
            };
        }

        @Override
        public InputStream stderr() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() {
            throw new AssertionError("the search must stop at the limit, not wait for git to finish");
        }

        @Override
        public Optional<Integer> waitFor(Duration timeout) throws InterruptedException {
            // the watchdog's wait: blocks until the search interrupts it, as for a process that keeps running
            new CountDownLatch(1).await();
            return Optional.empty();
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public void terminate(Duration grace) {
            terminations.incrementAndGet();
            alive = false;
        }
    }

    /** Hands out one prepared process and records the spec. */
    private static final class OneProcess implements ProcessRunner {
        private final RunningProcess process;
        ProcessSpec spec = ProcessSpec.of("none").build();

        OneProcess(RunningProcess process) {
            this.process = process;
        }

        @Override
        public ProcessResult run(ProcessSpec spec) {
            throw new AssertionError("grep streams through start()");
        }

        @Override
        public RunningProcess start(ProcessSpec spec) {
            this.spec = spec;
            return process;
        }
    }

    @Test
    void stopsReadingAndKillsGitAtTheLimit() {
        String record = COMMIT.hex() + ":dir/a:b c.txt\u000042\u0000hit: here\n";
        Endless git = new Endless(record);
        OneProcess runner = new OneProcess(git);
        try (RealGitObjects objects = new RealGitObjects(runner, dir)) {
            List<GrepMatch> matches = objects.grep(COMMIT, "hit", "**", 3);

            assertThat(matches)
                    .hasSize(3)
                    .allMatch(m -> m.equals(new GrepMatch(RepoPath.of("dir/a:b c.txt"), 42, "hit: here")));
        }
        assertThat(git.terminations.get()).isPositive();
        // three records and at most one buffer more, of an output that never ends
        assertThat(git.read.get()).isLessThanOrEqualTo(8192);
        assertThat(runner.spec.command())
                .containsSubsequence("git", "grep", "-z", "-I", "--max-count=3", "-e", "hit", COMMIT.hex(), "--", "**");
    }

    @Test
    void aBackslashPathIsKeptAndOnlyAPathRepoPathCannotHoldIsSkipped() {
        // a backslash is an ordinary character (F1-1). A "." segment is a name git fsck refuses
        String text = COMMIT.hex() + ":back\\slash.txt\u00001\u0000hit\n" + COMMIT.hex() + ":a/./b\u00003\u0000hit\n"
                + COMMIT.hex() + ":ok.txt\u00002\u0000hit\n";
        FinishedGrep git = new FinishedGrep(text);
        try (RealGitObjects objects = new RealGitObjects(new OneProcess(git), dir)) {
            assertThat(objects.grep(COMMIT, "hit", "**", 10))
                    .containsExactly(
                            new GrepMatch(RepoPath.of("back\\slash.txt"), 1, "hit"),
                            new GrepMatch(RepoPath.of("ok.txt"), 2, "hit"));
        }
    }

    @Test
    void exitOneIsNoMatchAndEveryHigherExitIsATypedFailure() {
        try (RealGitObjects objects = new RealGitObjects(new OneProcess(new FinishedGrep("", 1, "")), dir)) {
            assertThat(objects.grep(COMMIT, "hit", "**", 10)).isEmpty();
        }
        String corrupt = "fatal: unable to read tree " + COMMIT.hex() + "\n";
        try (RealGitObjects objects = new RealGitObjects(new OneProcess(new FinishedGrep("", 128, corrupt)), dir)) {
            assertThatThrownBy(() -> objects.grep(COMMIT, "hit", "**", 10))
                    .isInstanceOfSatisfying(GrepFailedException.class, e -> {
                        assertThat(e.reason()).isEqualTo(GrepFailedException.Reason.FAILED);
                        assertThat(e.detail()).isEmpty();
                    });
        }
        // a match printed before git failed is not returned as if the search were complete
        String partial = COMMIT.hex() + ":ok.txt\u00002\u0000hit\n";
        try (RealGitObjects objects = new RealGitObjects(new OneProcess(new FinishedGrep(partial, 2, corrupt)), dir)) {
            assertThatThrownBy(() -> objects.grep(COMMIT, "hit", "**", 10)).isInstanceOf(GrepFailedException.class);
        }
    }

    @Test
    void gitsOwnPatternAndPathspecErrorsAreTypedWithTheirReasonOnly() {
        String pattern = "a{2,1}";
        String regex = "fatal: -e option, 'a{2,1}': invalid repetition count(s)\n";
        try (RealGitObjects objects = new RealGitObjects(new OneProcess(new FinishedGrep("", 128, regex)), dir)) {
            assertThatThrownBy(() -> objects.grep(COMMIT, pattern, "**", 10))
                    .isInstanceOfSatisfying(GrepFailedException.class, e -> {
                        assertThat(e.reason()).isEqualTo(GrepFailedException.Reason.INVALID_PATTERN);
                        assertThat(e.detail()).isEqualTo("invalid repetition count(s)");
                    });
        }
        String older = "fatal: command line, 'a{2,1}': invalid repetition count(s)\n";
        try (RealGitObjects objects = new RealGitObjects(new OneProcess(new FinishedGrep("", 128, older)), dir)) {
            assertThatThrownBy(() -> objects.grep(COMMIT, pattern, "**", 10))
                    .isInstanceOfSatisfying(
                            GrepFailedException.class,
                            e -> assertThat(e.reason()).isEqualTo(GrepFailedException.Reason.INVALID_PATTERN));
        }
        // a message about another pattern is not taken for this one's
        String other = "fatal: -e option, 'zzz': invalid repetition count(s)\n";
        try (RealGitObjects objects = new RealGitObjects(new OneProcess(new FinishedGrep("", 128, other)), dir)) {
            assertThatThrownBy(() -> objects.grep(COMMIT, pattern, "**", 10))
                    .isInstanceOfSatisfying(
                            GrepFailedException.class,
                            e -> assertThat(e.reason()).isEqualTo(GrepFailedException.Reason.FAILED));
        }
        // git compiles each line of a multi-line pattern on its own and names the bad line only (F7-1)
        String multiLine = "fatal: -e option, '*y': repetition-operator operand invalid\n";
        try (RealGitObjects objects = new RealGitObjects(new OneProcess(new FinishedGrep("", 128, multiLine)), dir)) {
            assertThatThrownBy(() -> objects.grep(COMMIT, "x\n*y", "**", 10))
                    .isInstanceOfSatisfying(GrepFailedException.class, e -> {
                        assertThat(e.reason()).isEqualTo(GrepFailedException.Reason.INVALID_PATTERN);
                        assertThat(e.detail()).isEqualTo("repetition-operator operand invalid");
                    });
        }
        try (RealGitObjects objects = new RealGitObjects(new OneProcess(new FinishedGrep("", 128, multiLine)), dir)) {
            assertThatThrownBy(() -> objects.grep(COMMIT, "x\n*yz", "**", 10))
                    .as("a line the pattern doesn't have")
                    .isInstanceOfSatisfying(
                            GrepFailedException.class,
                            e -> assertThat(e.reason()).isEqualTo(GrepFailedException.Reason.FAILED));
        }
        String magic = "fatal: Invalid pathspec magic 'bad' in ':(bad)x'\n";
        try (RealGitObjects objects = new RealGitObjects(new OneProcess(new FinishedGrep("", 128, magic)), dir)) {
            assertThatThrownBy(() -> objects.grep(COMMIT, "hit", ":(bad)x", 10))
                    .isInstanceOfSatisfying(GrepFailedException.class, e -> {
                        assertThat(e.reason()).isEqualTo(GrepFailedException.Reason.INVALID_GLOB);
                        assertThat(e.detail()).isEqualTo("invalid pathspec magic");
                    });
        }
    }

    @Test
    void outputThatIsNotGrepOutputIsAnInfrastructureFault() {
        FinishedGrep git = new FinishedGrep("not a record\n");
        try (RealGitObjects objects = new RealGitObjects(new OneProcess(git), dir)) {
            assertThatThrownBy(() -> objects.grep(COMMIT, "hit", "**", 10)).isInstanceOf(InfrastructureException.class);
        }
    }

    /** A git grep that printed {@code stdout} and {@code stderr} and exited with {@code exit}, 0 by default. */
    private static final class FinishedGrep implements RunningProcess {
        private final byte[] stdout;
        private final int exit;
        private final byte[] stderr;

        FinishedGrep(String stdout) {
            this(stdout, 0, "");
        }

        FinishedGrep(String stdout, int exit, String stderr) {
            this.stdout = stdout.getBytes(StandardCharsets.UTF_8);
            this.exit = exit;
            this.stderr = stderr.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public long pid() {
            return 2;
        }

        @Override
        public OutputStream stdin() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public InputStream stdout() {
            return new ByteArrayInputStream(stdout);
        }

        @Override
        public InputStream stderr() {
            return new ByteArrayInputStream(stderr);
        }

        @Override
        public int waitFor() {
            return exit;
        }

        @Override
        public Optional<Integer> waitFor(Duration timeout) {
            return Optional.of(exit);
        }

        @Override
        public boolean isAlive() {
            return false;
        }

        @Override
        public void terminate(Duration grace) {}
    }
}
