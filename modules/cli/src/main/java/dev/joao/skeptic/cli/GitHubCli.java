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
 * Type-safe wrapper for the GitHub CLI with read-only verb allow lists (replay-format.md §Recorder).
 * Refuses write operations, mutations, file indirection and --hostname.
 */
public final class GitHubCli {
    private final ProcessRunner runner;

    public GitHubCli(ProcessRunner runner) {
        this.runner = runner;
    }

    /**
     * Runs a gh command with read-only validation.
     *
     * @param workingDirectory the directory to run from
     * @param args arguments after "gh" (e.g. ["pr", "view", "123"])
     * @return the process result
     * @throws SecurityException if the command is not allowed by the read-only allow list
     */
    public ProcessResult run(Path workingDirectory, String... args) {
        return run(workingDirectory, Arrays.asList(args));
    }

    /**
     * Runs a gh command with read-only validation.
     *
     * @param workingDirectory the directory to run from
     * @param args arguments after "gh"
     * @return the process result
     * @throws SecurityException if the command is not allowed by the read-only allow list
     */
    public ProcessResult run(Path workingDirectory, List<String> args) {
        // Validate against allow list
        Optional<String> error = AllowListValidator.validateGh(args);
        if (error.isPresent()) {
            throw new SecurityException("gh command refused: " + error.get());
        }

        // Build full command
        List<String> command = new java.util.ArrayList<>();
        command.add("gh");
        command.addAll(args);

        ProcessSpec spec = ProcessSpec.of(command).in(workingDirectory).build();

        return runner.run(spec);
    }

    /**
     * Runs gh pr view.
     *
     * @param workingDirectory the directory to run from
     * @param prNumber the PR number
     * @param jsonFields fields to include in JSON output
     * @return the JSON output
     */
    public String prView(Path workingDirectory, int prNumber, String jsonFields) {
        ProcessResult result = run(workingDirectory, "pr", "view", String.valueOf(prNumber), "--json", jsonFields);
        if (!result.succeeded()) {
            throw new InfrastructureException("gh pr view failed: " + result.stderrText());
        }
        return result.stdoutText();
    }

    /**
     * Runs gh pr list.
     */
    public String prList(Path workingDirectory, String... args) {
        List<String> command = new java.util.ArrayList<>();
        command.add("pr");
        command.add("list");
        command.addAll(Arrays.asList(args));
        ProcessResult result = run(workingDirectory, command);
        if (!result.succeeded()) {
            throw new InfrastructureException("gh pr list failed: " + result.stderrText());
        }
        return result.stdoutText();
    }

    /**
     * Runs gh api graphql with a query and variables.
     */
    public String apiGraphql(Path workingDirectory, String query, java.util.Map<String, String> variables) {
        List<String> command = new java.util.ArrayList<>();
        command.add("api");
        command.add("graphql");
        command.add("-f");
        command.add("query=" + query);
        for (java.util.Map.Entry<String, String> entry : variables.entrySet()) {
            command.add("-F");
            command.add(entry.getKey() + "=" + entry.getValue());
        }
        ProcessResult result = run(workingDirectory, command);
        if (!result.succeeded()) {
            throw new InfrastructureException("gh api graphql failed: " + result.stderrText());
        }
        return result.stdoutText();
    }

    /**
     * Runs gh auth status.
     */
    public ProcessResult authStatus(Path workingDirectory) {
        return run(workingDirectory, "auth", "status");
    }
}
