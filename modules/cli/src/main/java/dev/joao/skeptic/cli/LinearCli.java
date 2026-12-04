package dev.joao.skeptic.cli;

import dev.joao.skeptic.cli.internal.AllowListValidator;
import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Type-safe wrapper for the Linear CLI with read-only verb allow lists (replay-format.md §Recorder).
 * Refuses write operations.
 */
public final class LinearCli {
    private final ProcessRunner runner;

    public LinearCli(ProcessRunner runner) {
        this.runner = runner;
    }

    /**
     * Runs a linear command with read-only validation.
     *
     * @param workingDirectory the directory to run from
     * @param args arguments after "linear"
     * @return the process result
     * @throws SecurityException if the command is not allowed by the read-only allow list
     */
    public ProcessResult run(Path workingDirectory, String... args) {
        return run(workingDirectory, Arrays.asList(args));
    }

    /**
     * Runs a linear command with read-only validation.
     *
     * @param workingDirectory the directory to run from
     * @param args arguments after "linear"
     * @return the process result
     * @throws SecurityException if the command is not allowed by the read-only allow list
     */
    public ProcessResult run(Path workingDirectory, List<String> args) {
        // Validate against allow list
        Optional<String> error = AllowListValidator.validateLinear(args);
        if (error.isPresent()) {
            throw new SecurityException("linear command refused: " + error.get());
        }

        // Build full command
        List<String> command = new java.util.ArrayList<>();
        command.add("linear");
        command.addAll(args);

        ProcessSpec spec = ProcessSpec.of(command).in(workingDirectory).build();

        return runner.run(spec);
    }

    /**
     * Runs linear issue view.
     *
     * @param workingDirectory the directory to run from
     * @param issueId the issue ID (e.g., "OA-1234")
     * @return the JSON output
     */
    public String issueView(Path workingDirectory, String issueId) {
        ProcessResult result = run(workingDirectory, "issue", "view", issueId, "--format=json");
        if (!result.succeeded()) {
            throw new InfrastructureException("linear issue view failed: " + result.stderrText());
        }
        return result.stdoutText();
    }
}
