package dev.joao.skeptic.ai.internal.runner;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The wrapper {@code claude} starts under (wave 3 review F4-2, F4-6). The JVM is played by a perl process that holds
 * the write end of the wrapper's stdin pipe, as the JVM does, and is then killed without any clean-up. Waits are on
 * process exit and files, bounded only as hang guards.
 */
class ProcessGroupsTest {
    private static final long HANG_GUARD_SECONDS = 120;

    /** Forks the wrapped command with a pipe on its stdin, prints its pid, then holds the write end until killed. */
    private static final String FAKE_JVM = "pipe(my $r, my $w) or die \"pipe: $!\\n\";"
            + " my $pid = fork; defined $pid or die \"fork: $!\\n\";"
            + " if ($pid == 0) { open(STDIN, '<&', $r) or die; close $w; exec { $ARGV[0] } @ARGV; exit 127 }"
            + " close $r; $| = 1; print \"$pid\\n\"; sleep 1000 while 1;";

    @TempDir
    Path temp;

    private final ProcessRunner processes = ProcessRunners.jdk();

    private RunningProcess fakeJvm(List<String> wrapped) {
        List<String> command = new ArrayList<>(List.of("/usr/bin/perl", "-e", FAKE_JVM, "--"));
        command.addAll(wrapped);
        return processes.start(ProcessSpec.of(command)
                .in(temp)
                .env(Map.of("PATH", "/usr/bin:/bin"))
                .cleanEnvironment()
                .timeout(Duration.ofMinutes(5))
                .build());
    }

    private static long firstLine(RunningProcess process) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(process.stdout(), StandardCharsets.UTF_8));
        return Long.parseLong(reader.readLine().strip());
    }

    private static void awaitFile(Path file) throws InterruptedException {
        long guard = System.nanoTime() + TimeUnit.SECONDS.toNanos(HANG_GUARD_SECONDS);
        while (!Files.exists(file) || fileIsEmpty(file)) {
            assertThat(System.nanoTime() - guard)
                    .as("hang guard waiting for %s", file)
                    .isNegative();
            Thread.sleep(20);
        }
    }

    private static boolean fileIsEmpty(Path file) {
        try {
            return Files.readString(file).isBlank();
        } catch (java.io.IOException e) {
            return true;
        }
    }

    private static void awaitExit(long pid) throws Exception {
        Optional<ProcessHandle> handle = ProcessHandle.of(pid);
        if (handle.isPresent()) {
            handle.get().onExit().get(HANG_GUARD_SECONDS, TimeUnit.SECONDS);
        }
        assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive)).isNotEqualTo(Optional.of(true));
    }

    @Test
    void claudeAndItsGroupDieWhenTheJvmDiesWithoutClosingAnything() throws Exception {
        Path childPid = temp.resolve("child.pid");
        // claude, played by a shell that starts a child in its group and waits
        List<String> claude = List.of("/bin/sh", "-c", "/bin/sleep 300 & echo $! > " + childPid + "; wait");
        RunningProcess jvm = fakeJvm(ProcessGroups.wrap(claude));
        long claudePid = firstLine(jvm);
        awaitFile(childPid);
        long child = Long.parseLong(Files.readString(childPid).strip());
        try {
            // SIGKILL: nothing runs in the JVM, the kernel only closes its file descriptors
            ProcessHandle.of(jvm.pid()).orElseThrow().destroyForcibly();

            awaitExit(claudePid);
            awaitExit(child);
        } finally {
            ProcessHandle.of(claudePid).ifPresent(ProcessHandle::destroyForcibly);
            ProcessHandle.of(child).ifPresent(ProcessHandle::destroyForcibly);
        }
    }

    @Test
    void whileTheJvmLivesClaudeKeepsRunningAndReadsNothingFromItsPipe() throws Exception {
        Path stdinSeen = temp.resolve("stdin.txt");
        Path ready = temp.resolve("ready");
        // claude reads its stdin to the end at once, then waits: it must see an empty stdin, not the JVM's pipe
        List<String> claude =
                List.of("/bin/sh", "-c", "cat > " + stdinSeen + "; echo ok > " + ready + "; exec /bin/sleep 300");
        RunningProcess jvm = fakeJvm(ProcessGroups.wrap(claude));
        long claudePid = firstLine(jvm);
        try {
            awaitFile(ready);
            assertThat(Files.readString(stdinSeen)).isEmpty();
            assertThat(ProcessHandle.of(claudePid).map(ProcessHandle::isAlive)).contains(true);
        } finally {
            ProcessHandle.of(jvm.pid()).ifPresent(ProcessHandle::destroyForcibly);
            awaitExit(claudePid);
        }
    }

    @Test
    void aMissingExecutableIsReportedByTheWrapperWithItsOwnExitCode() throws Exception {
        Path missing = temp.resolve("no-such-claude");
        RunningProcess wrapper = processes.start(ProcessSpec.of(ProcessGroups.wrap(List.of(missing.toString())))
                .in(temp)
                .env(Map.of("PATH", "/usr/bin:/bin"))
                .cleanEnvironment()
                .openStdin()
                .timeout(Duration.ofMinutes(1))
                .build());
        String stderr = new String(wrapper.stderr().readAllBytes(), StandardCharsets.UTF_8);
        int exit = wrapper.waitFor();
        wrapper.stdin().close();

        assertThat(exit).isEqualTo(ProcessGroups.CANNOT_RUN_EXIT);
        assertThat(stderr).startsWith(ProcessGroups.CANNOT_RUN_PREFIX);
        assertThat(ProcessGroups.cannotRun(exit, stderr)).isTrue();
        assertThat(ProcessGroups.cannotRun(exit, "claude: some other failure")).isFalse();
        assertThat(ProcessGroups.cannotRun(1, stderr)).isFalse();
    }
}
