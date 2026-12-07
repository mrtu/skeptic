package dev.joao.skeptic.cli.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import dev.joao.skeptic.core.testing.ProcessRunnerContract;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

/** JdkProcessRunner tests, including the shared contract and tree-kill verification. */
public final class JdkProcessRunnerTest extends ProcessRunnerContract {

    @Override
    protected ProcessRunner runner() {
        return new JdkProcessRunner();
    }

    @Test
    void killLeavesNoOrphanChildren() throws Exception {
        // Spawn a shell that starts two background sleeps
        RunningProcess p = runner().start(ProcessSpec.of("sh", "-c", "sleep 300 & sleep 300 & wait")
                .in(dir)
                .build());

        // Give the background processes time to start
        Thread.sleep(500);

        // Get descendants before terminating
        long rootPid = p.pid();
        long childCount =
                ProcessHandle.of(rootPid).map(h -> h.descendants().count()).orElse(0L);

        // Should have at least the two sleep processes
        assertThat(childCount).isGreaterThanOrEqualTo(2);

        // Terminate with grace period
        p.terminate(Duration.ofMillis(500));

        // Verify no descendants survive
        long survivingDescendants =
                ProcessHandle.of(rootPid).map(h -> h.descendants().count()).orElse(0L);

        assertThat(survivingDescendants).isZero();
        assertThat(p.isAlive()).isFalse();
    }

    /**
     * A root that dies on SIGTERM, whose child ignores SIGTERM and prints its pid. Before F1-4 the child got SIGKILL
     * only when the root was still alive after the grace, so here it kept running.
     */
    private static final String STUBBORN_CHILD = "sh -c 'trap \"\" TERM; echo $$; exec sleep 300' & wait";

    /** Whether the process is gone within {@code wait}: waits on its exit, never on a fixed sleep. */
    private static boolean exitsWithin(long pid, Duration wait) throws Exception {
        Optional<ProcessHandle> handle = ProcessHandle.of(pid);
        if (handle.isEmpty()) {
            return true;
        }
        try {
            handle.get().onExit().get(wait.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        }
    }

    private static void kill(long pid) {
        ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
    }

    @Test
    void terminateKillsAChildThatIgnoresSigtermAfterItsParentObeyed() throws Exception {
        RunningProcess p = runner().start(
                        ProcessSpec.of("sh", "-c", STUBBORN_CHILD).in(dir).build());
        long child;
        try (BufferedReader out = new BufferedReader(new InputStreamReader(p.stdout(), StandardCharsets.UTF_8))) {
            // the child has set its trap once it prints
            child = Long.parseLong(out.readLine().strip());
            try {
                p.terminate(Duration.ofMillis(300));

                assertThat(p.isAlive()).as("the root obeyed SIGTERM").isFalse();
                assertThat(exitsWithin(child, Duration.ofSeconds(5)))
                        .as("the child that ignored SIGTERM got SIGKILL after the grace")
                        .isTrue();
            } finally {
                kill(child);
            }
        }
    }

    @Test
    void aTimeoutKillsAChildThatIgnoresSigtermAfterItsParentObeyed() throws Exception {
        ProcessResult result = runner().run(ProcessSpec.of("sh", "-c", STUBBORN_CHILD)
                .in(dir)
                .timeout(Duration.ofMillis(500))
                .build());
        long child = Long.parseLong(result.stdoutText().strip());
        try {
            assertThat(result.timedOut()).isTrue();
            assertThat(exitsWithin(child, Duration.ofSeconds(5))).isTrue();
        } finally {
            kill(child);
        }
    }

    @Test
    void theTreeKillWaitsForTheRootAndLeavesNothingAlive() throws Exception {
        Process root = new ProcessBuilder("sh", "-c", STUBBORN_CHILD).start();
        try (BufferedReader out =
                new BufferedReader(new InputStreamReader(root.getInputStream(), StandardCharsets.UTF_8))) {
            long child = Long.parseLong(out.readLine().strip());
            try {
                JdkProcessRunner.terminateTree(root.toHandle(), Duration.ofMillis(200));
                assertThat(root.isAlive()).isFalse();
                assertThat(exitsWithin(child, Duration.ofSeconds(5))).isTrue();
            } finally {
                kill(child);
            }
        }
    }
}
