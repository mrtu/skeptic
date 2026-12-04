package dev.joao.skeptic.cli;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for GitHubCli using ScriptedProcessRunner. */
final class GitHubCliTest {

    @TempDir
    Path tempDir;

    @Test
    void allowsGhPrView() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("gh", "pr", "view"), ProcessResult.ok("{\"number\":123}"));

        GitHubCli gh = new GitHubCli(runner);
        String result = gh.prView(tempDir, 123, "number");

        assertThat(result).contains("\"number\":123");
    }

    @Test
    void allowsGhAuthStatus() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("gh", "auth", "status"), ProcessResult.ok("Logged in"));

        GitHubCli gh = new GitHubCli(runner);
        ProcessResult result = gh.authStatus(tempDir);

        assertThat(result.succeeded()).isTrue();
    }

    @Test
    void allowsGhApiGraphqlQuery() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("gh", "api", "graphql"), ProcessResult.ok("{\"data\":{}}"));

        GitHubCli gh = new GitHubCli(runner);
        String result = gh.apiGraphql(tempDir, "query { viewer { login } }", Map.of("owner", "netspringio"));

        assertThat(result).contains("\"data\"");
    }

    @Test
    void refusesGhPrReview() {
        GitHubCli gh = new GitHubCli(new ScriptedProcessRunner());

        assertThatThrownBy(() -> gh.run(tempDir, "pr", "review", "123", "--approve"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("refused");
    }

    @Test
    void refusesGhApiMutation() {
        GitHubCli gh = new GitHubCli(new ScriptedProcessRunner());

        assertThatThrownBy(() -> gh.run(tempDir, "api", "graphql", "-f", "query=mutation { updatePullRequest }"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("mutation");
    }

    @Test
    void refusesGhApiWithMethodPost() {
        GitHubCli gh = new GitHubCli(new ScriptedProcessRunner());

        assertThatThrownBy(() -> gh.run(tempDir, "api", "-X", "POST", "repos/owner/repo/issues"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("GET");
    }

    @Test
    void refusesGhWithHostname() {
        GitHubCli gh = new GitHubCli(new ScriptedProcessRunner());

        assertThatThrownBy(() -> gh.run(tempDir, "pr", "view", "123", "--hostname", "ghe.example.com"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("hostname");
    }

    @Test
    void refusesFileIndirection() {
        GitHubCli gh = new GitHubCli(new ScriptedProcessRunner());

        assertThatThrownBy(() -> gh.run(tempDir, "pr", "view", "@latest"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("@-prefixed");
    }

    @Test
    void refusesGhApiOnNonReposPath() {
        GitHubCli gh = new GitHubCli(new ScriptedProcessRunner());

        assertThatThrownBy(() -> gh.run(tempDir, "api", "user/repos"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("path");
    }

    @Test
    void refusesFieldFlagsOnNonGraphqlEndpoint() {
        GitHubCli gh = new GitHubCli(new ScriptedProcessRunner());

        assertThatThrownBy(() -> gh.run(tempDir, "api", "repos/owner/repo/pulls/123", "-f", "state=closed"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("-f");
    }
}
