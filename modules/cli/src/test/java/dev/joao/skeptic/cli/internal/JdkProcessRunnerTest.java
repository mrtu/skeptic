package dev.joao.skeptic.cli.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import dev.joao.skeptic.core.testing.ProcessRunnerContract;
import java.time.Duration;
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
}
