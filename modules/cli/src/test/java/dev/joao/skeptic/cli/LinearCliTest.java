package dev.joao.skeptic.cli;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for LinearCli using ScriptedProcessRunner. */
final class LinearCliTest {

    @TempDir
    Path tempDir;

    @Test
    void allowsLinearIssueView() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("linear", "issue", "view"), ProcessResult.ok("{\"id\":\"OA-123\"}"));

        LinearCli linear = new LinearCli(runner);
        String result = linear.issueView(tempDir, "OA-123");

        assertThat(result).contains("\"id\":\"OA-123\"");
    }

    @Test
    void refusesLinearIssueUpdate() {
        LinearCli linear = new LinearCli(new ScriptedProcessRunner());

        assertThatThrownBy(() -> linear.run(tempDir, "issue", "update", "OA-123", "--state", "done"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("refused");
    }

    @Test
    void refusesLinearIssueCreate() {
        LinearCli linear = new LinearCli(new ScriptedProcessRunner());

        assertThatThrownBy(() -> linear.run(tempDir, "issue", "create", "--title", "New issue"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("refused");
    }
}
