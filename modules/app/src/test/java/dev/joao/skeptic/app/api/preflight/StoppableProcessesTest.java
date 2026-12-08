package dev.joao.skeptic.app.api.preflight;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * The pre-flight's process runner (F6-2, F10-2): closing it stops the long-running processes it started and refuses
 * to start more, but short commands still run, so the canary run's leftover sweep ({@code ps}, {@code lsof},
 * {@code kill}) still works while the app stops.
 */
class StoppableProcessesTest {
    private final StoppableProcesses processes = new StoppableProcesses(ProcessRunners.jdk(), Duration.ofSeconds(2));

    @Test
    void closingStopsWhatItStartedAndRefusesToStartMore() throws Exception {
        RunningProcess sleeper =
                processes.start(ProcessSpec.of("/bin/sleep", "60").build());
        assertThat(processes.alive()).isEqualTo(1);

        processes.close();

        assertThat(sleeper.isAlive()).isFalse();
        assertThatThrownBy(
                        () -> processes.start(ProcessSpec.of("/bin/sleep", "60").build()))
                .isInstanceOf(InfrastructureException.class);
    }

    @Test
    void aShortCommandStillRunsAfterClose() {
        processes.close();

        assertThat(processes
                        .run(ProcessSpec.of("/bin/echo", "swept")
                                .timeout(Duration.ofSeconds(10))
                                .build())
                        .stdoutText())
                .isEqualTo("swept\n");
    }
}
