package dev.joao.skeptic.reviewfile.lint;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class ReviewLintTest {
    @TempDir
    Path tempDir;

    @Test
    void passWithNoViolations() throws Exception {
        Path skillDir = tempDir.resolve("skill");
        Files.createDirectories(skillDir.resolve("scripts"));
        Path file = tempDir.resolve("review.md");
        Files.writeString(file, "# PR #123 Review\n");

        String jsonOutput = "[]";
        ScriptedProcessRunner runner =
                new ScriptedProcessRunner().on(cmd("python3"), spec -> ProcessResult.ok(jsonOutput));

        ReviewLint lint = new ReviewLint(skillDir, runner);
        LintResult result = lint.lint(file, PrNumber.of(123), LocalDate.of(2026, 9, 9), Optional.empty());

        assertEquals(LintResult.Outcome.PASSED, result.outcome());
        assertTrue(result.violations().isEmpty());
        assertTrue(result.passed());

        assertEquals(1, runner.calls().size());
        var call = runner.calls().get(0);
        assertEquals("python3", call.executable());
        assertTrue(call.command()
                .contains(skillDir.resolve("scripts/review_lint.py")
                        .toAbsolutePath()
                        .toString()));
        assertTrue(call.command().contains(file.toAbsolutePath().toString()));
        assertTrue(call.command().contains("--pr"));
        assertTrue(call.command().contains("123"));
        assertTrue(call.command().contains("--skill-version"));
        assertTrue(call.command().contains("2026-09-09"));
        assertTrue(call.command().contains("--no-previous"));
        assertTrue(call.command().contains("--json"));
    }

    @Test
    void failWithViolations() throws Exception {
        Path skillDir = tempDir.resolve("skill");
        Files.createDirectories(skillDir.resolve("scripts"));
        Path file = tempDir.resolve("review.md");
        Files.writeString(file, "# PR #123 Review\n");

        String jsonOutput = """
                [
                  {
                    "code": "R015",
                    "severity": "E",
                    "line": 42,
                    "message": "finding id 123-W1 is under Blockers but should be under Warnings"
                  },
                  {
                    "code": "R030",
                    "severity": "E",
                    "line": 1,
                    "message": "no '### Not verified' section"
                  }
                ]
                """;

        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(
                        cmd("python3"),
                        spec -> new ProcessResult(
                                1, jsonOutput.getBytes(), new byte[0], java.time.Duration.ZERO, false));

        ReviewLint lint = new ReviewLint(skillDir, runner);
        LintResult result = lint.lint(file, PrNumber.of(123), LocalDate.of(2026, 9, 9), Optional.empty());

        assertEquals(LintResult.Outcome.FAILED, result.outcome());
        assertFalse(result.passed());
        assertEquals(2, result.violations().size());

        LintViolation v1 = result.violations().get(0);
        assertEquals("R015", v1.ruleId());
        assertEquals(Optional.of(42), v1.line());
        assertTrue(v1.message().contains("123-W1"));

        LintViolation v2 = result.violations().get(1);
        assertEquals("R030", v2.ruleId());
        assertEquals(Optional.of(1), v2.line());
        assertTrue(v2.message().contains("Not verified"));
    }

    @Test
    void failWithSeveralRules() throws Exception {
        Path skillDir = tempDir.resolve("skill");
        Files.createDirectories(skillDir.resolve("scripts"));
        Path file = tempDir.resolve("review.md");
        Files.writeString(file, "# PR #123 Review\n");

        String jsonOutput = """
                [
                  {
                    "code": "R001",
                    "severity": "E",
                    "line": 10,
                    "message": "first error"
                  },
                  {
                    "code": "R002",
                    "severity": "E",
                    "line": 20,
                    "message": "second error"
                  },
                  {
                    "code": "R003",
                    "severity": "W",
                    "line": 30,
                    "message": "third error"
                  }
                ]
                """;

        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(
                        cmd("python3"),
                        spec -> new ProcessResult(
                                1, jsonOutput.getBytes(), new byte[0], java.time.Duration.ZERO, false));

        ReviewLint lint = new ReviewLint(skillDir, runner);
        LintResult result = lint.lint(file, PrNumber.of(123), LocalDate.of(2026, 9, 9), Optional.empty());

        assertEquals(LintResult.Outcome.FAILED, result.outcome());
        assertEquals(3, result.violations().size());
    }

    @Test
    void linterErrorOnNonJsonOutput() throws Exception {
        Path skillDir = tempDir.resolve("skill");
        Files.createDirectories(skillDir.resolve("scripts"));
        Path file = tempDir.resolve("review.md");
        Files.writeString(file, "# PR #123 Review\n");

        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(
                        cmd("python3"),
                        spec -> new ProcessResult(
                                1, "not json at all\n".getBytes(), new byte[0], java.time.Duration.ZERO, false));

        ReviewLint lint = new ReviewLint(skillDir, runner);
        LintResult result = lint.lint(file, PrNumber.of(123), LocalDate.of(2026, 9, 9), Optional.empty());

        assertEquals(LintResult.Outcome.LINTER_ERROR, result.outcome());
        assertTrue(result.violations().isEmpty());
        assertTrue(result.rawOutput().contains("non-JSON output"));
    }

    @Test
    void linterErrorOnExitCode2() throws Exception {
        Path skillDir = tempDir.resolve("skill");
        Files.createDirectories(skillDir.resolve("scripts"));
        Path file = tempDir.resolve("review.md");
        Files.writeString(file, "# PR #123 Review\n");

        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(
                        cmd("python3"),
                        spec -> new ProcessResult(
                                2, new byte[0], "file not found\n".getBytes(), java.time.Duration.ZERO, false));

        ReviewLint lint = new ReviewLint(skillDir, runner);
        LintResult result = lint.lint(file, PrNumber.of(123), LocalDate.of(2026, 9, 9), Optional.empty());

        assertEquals(LintResult.Outcome.LINTER_ERROR, result.outcome());
        assertTrue(result.violations().isEmpty());
        assertTrue(result.rawOutput().contains("exit code 2"));
    }

    @Test
    void linterErrorOnTimeout() throws Exception {
        Path skillDir = tempDir.resolve("skill");
        Files.createDirectories(skillDir.resolve("scripts"));
        Path file = tempDir.resolve("review.md");
        Files.writeString(file, "# PR #123 Review\n");

        ScriptedProcessRunner runner = new ScriptedProcessRunner()
                .on(
                        cmd("python3"),
                        spec -> new ProcessResult(
                                143, new byte[0], new byte[0], java.time.Duration.ofSeconds(31), true));

        ReviewLint lint = new ReviewLint(skillDir, runner);
        LintResult result = lint.lint(file, PrNumber.of(123), LocalDate.of(2026, 9, 9), Optional.empty());

        assertEquals(LintResult.Outcome.LINTER_ERROR, result.outcome());
        assertTrue(result.violations().isEmpty());
        assertTrue(result.rawOutput().contains("timed out"));
    }

    @Test
    void previousPathArgument() throws Exception {
        Path skillDir = tempDir.resolve("skill");
        Files.createDirectories(skillDir.resolve("scripts"));
        Path file = tempDir.resolve("review.md");
        Path previous = tempDir.resolve("previous.md");
        Files.writeString(file, "# PR #123 Review\n");
        Files.writeString(previous, "# PR #123 Review - old\n");

        ScriptedProcessRunner runner = new ScriptedProcessRunner().on(cmd("python3"), spec -> ProcessResult.ok("[]"));

        ReviewLint lint = new ReviewLint(skillDir, runner);
        LintResult result = lint.lint(file, PrNumber.of(123), LocalDate.of(2026, 9, 9), Optional.of(previous));

        assertEquals(LintResult.Outcome.PASSED, result.outcome());

        var call = runner.calls().get(0);
        assertTrue(call.command().contains("--previous"));
        assertTrue(call.command().contains(previous.toAbsolutePath().toString()));
        assertFalse(call.command().contains("--no-previous"));
    }

    @Test
    void noPreviousArgument() throws Exception {
        Path skillDir = tempDir.resolve("skill");
        Files.createDirectories(skillDir.resolve("scripts"));
        Path file = tempDir.resolve("review.md");
        Files.writeString(file, "# PR #123 Review\n");

        ScriptedProcessRunner runner = new ScriptedProcessRunner().on(cmd("python3"), spec -> ProcessResult.ok("[]"));

        ReviewLint lint = new ReviewLint(skillDir, runner);
        LintResult result = lint.lint(file, PrNumber.of(123), LocalDate.of(2026, 9, 9), Optional.empty());

        assertEquals(LintResult.Outcome.PASSED, result.outcome());

        var call = runner.calls().get(0);
        assertTrue(call.command().contains("--no-previous"));
        assertFalse(call.command().contains("--previous"));
    }

    @Test
    void passKeepsWarnings(@org.junit.jupiter.api.io.TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("review.md");
        Files.writeString(file, "# PR #103 Review\n");
        String json = "[{\"code\":\"R015\",\"severity\":\"W\",\"line\":\"33\",\"message\":\"bare basename\"}]";
        ScriptedProcessRunner runner = new ScriptedProcessRunner().on(cmd("python3"), spec -> ProcessResult.ok(json));

        LintResult result = new ReviewLint(tempDir, runner)
                .lint(file, PrNumber.of(103), LocalDate.of(2026, 9, 9), Optional.empty());

        assertEquals(LintResult.Outcome.PASSED, result.outcome());
        assertEquals(1, result.violations().size());
        assertEquals("W", result.violations().getFirst().severity());
        assertEquals(Optional.of(33), result.violations().getFirst().line());
    }
}
