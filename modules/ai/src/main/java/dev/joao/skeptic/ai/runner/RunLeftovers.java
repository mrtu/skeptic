package dev.joao.skeptic.ai.runner;

import dev.joao.skeptic.ai.internal.runner.Leftovers;
import dev.joao.skeptic.core.process.ProcessRunner;
import java.nio.file.Path;

/**
 * The sweep a run does when it ends, for a run that never ended in this process: a review left {@code INTERRUPTED}
 * when the JVM died. The watchdog kills {@code claude}'s group then, but a process that left the group lives on
 * in the run's {@code repo/} or {@code work/}, and a resume would spare it, being older than the new {@code claude}
 * (wave 4 review, F8-2). The start-up recovery sweeps each such run's root before anything can resume it.
 */
public final class RunLeftovers {
    private RunLeftovers() {}

    /**
     * Kills the processes working in {@code runRoot}'s {@code repo/} or {@code work/} that started after the run root
     * was made, except the JVM's own family.
     *
     * @return how many were killed. Zero for a run root that no longer exists
     */
    public static int sweep(ProcessRunner processes, Path runRoot) {
        return new Leftovers(processes, runRoot).sweep().size();
    }
}
