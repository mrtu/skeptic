package dev.joao.skeptic.cli;

import dev.joao.skeptic.cli.internal.JdkProcessRunner;
import dev.joao.skeptic.core.process.ProcessRunner;

/** The one way other modules obtain a real {@link ProcessRunner}. */
public final class ProcessRunners {

    private ProcessRunners() {}

    /** Argv only, bounded output, kills the whole process tree on terminate. */
    public static ProcessRunner jdk() {
        return new JdkProcessRunner();
    }
}
