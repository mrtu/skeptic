package dev.joao.skeptic.cli;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for preflight checks using ScriptedProcessRunner. */
final class PreflightTest {

    @TempDir
    Path tempDir;

    @Test
    void ghAuthCheckSucceeds() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(cmd("gh", "auth", "status"), ProcessResult.ok("Logged in to github.com"));

        Preflight preflight = new Preflight(runner);
        Preflight.GhAuthResult result = preflight.checkGhAuth(tempDir);

        assertThat(result.authenticated()).isTrue();
        assertThat(result.stdout()).contains("Logged in");
    }

    @Test
    void ghAuthCheckFailsWhenNotAuthenticated() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("gh", "auth", "status"), ProcessResult.failed(1, "Not logged in"));

        Preflight preflight = new Preflight(runner);
        Preflight.GhAuthResult result = preflight.checkGhAuth(tempDir);

        assertThat(result.authenticated()).isFalse();
        assertThat(result.stderr()).contains("Not logged in");
    }

    @Test
    void linearPresenceCheckSucceeds() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("linear", "--version"), ProcessResult.ok("2.3.0"));

        Preflight preflight = new Preflight(runner);
        Preflight.LinearPresenceResult result = preflight.checkLinearPresence(tempDir);

        assertThat(result.present()).isTrue();
        assertThat(result.version()).hasValue("2.3.0");
    }

    @Test
    void linearPresenceCheckFailsWhenMissing() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner();

        Preflight preflight = new Preflight(runner);
        Preflight.LinearPresenceResult result = preflight.checkLinearPresence(tempDir);

        assertThat(result.present()).isFalse();
        assertThat(result.version()).isEmpty();
    }

    @Test
    void adcCheckSucceeds() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(
                        cmd("gcloud", "auth", "application-default", "print-access-token"),
                        ProcessResult.ok("ya29.some-token"));

        Preflight preflight = new Preflight(runner);
        Preflight.AdcResult result = preflight.checkAdc(tempDir);

        assertThat(result.configured()).isTrue();
    }

    @Test
    void adcCheckFailsWhenNotConfigured() {
        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(
                        cmd("gcloud", "auth", "application-default", "print-access-token"),
                        ProcessResult.failed(1, "Not configured"));

        Preflight preflight = new Preflight(runner);
        Preflight.AdcResult result = preflight.checkAdc(tempDir);

        assertThat(result.configured()).isFalse();
    }

    @Test
    void claudeVersionCheckSucceeds() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("claude", "--version"), ProcessResult.ok("2.5.0"));

        Preflight preflight = new Preflight(runner);
        Preflight.ClaudeVersionResult result = preflight.checkClaudeVersion(tempDir, "2.4.0");

        assertThat(result.meetsMinimum()).isTrue();
        assertThat(result.actualVersion()).hasValue("2.5.0");
    }

    @Test
    void claudeVersionCheckFailsWhenBelowMinimum() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("claude", "--version"), ProcessResult.ok("2.3.0"));

        Preflight preflight = new Preflight(runner);
        Preflight.ClaudeVersionResult result = preflight.checkClaudeVersion(tempDir, "2.4.0");

        assertThat(result.meetsMinimum()).isFalse();
        assertThat(result.actualVersion()).hasValue("2.3.0");
        assertThat(result.minimumVersion()).isEqualTo("2.4.0");
    }

    @Test
    void claudeVersionCheckHandlesVersionPrefix() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("claude", "--version"), ProcessResult.ok("v3.0.0"));

        Preflight preflight = new Preflight(runner);
        Preflight.ClaudeVersionResult result = preflight.checkClaudeVersion(tempDir, "2.5.0");

        assertThat(result.meetsMinimum()).isTrue();
    }

    @Test
    void claudeVersionCheckHandlesComplexVersions() {
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("claude", "--version"), ProcessResult.ok("2.4.1-beta"));

        Preflight preflight = new Preflight(runner);
        Preflight.ClaudeVersionResult result = preflight.checkClaudeVersion(tempDir, "2.4.0");

        assertThat(result.meetsMinimum()).isTrue();
    }
}
