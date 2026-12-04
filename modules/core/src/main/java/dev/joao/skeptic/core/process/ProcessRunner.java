package dev.joao.skeptic.core.process;

/**
 * The only way Skeptic runs external processes (IMPLEMENTATION §2.3). Commands are argument arrays,
 * never shell strings, and never contain {@code ~}.
 *
 * <p>Implementations: {@code cli} (real processes). Fake: {@code ScriptedProcessRunner}. Contract:
 * {@code ProcessRunnerContract}.
 */
public interface ProcessRunner {
    /**
     * Runs to completion and captures both streams. A command that cannot start (for example, not found)
     * throws {@link dev.joao.skeptic.core.InfrastructureException}. A non-zero exit is a normal result.
     */
    ProcessResult run(ProcessSpec spec);

    /** Starts a long-running process, such as {@code claude}, whose output is streamed. */
    RunningProcess start(ProcessSpec spec);
}
