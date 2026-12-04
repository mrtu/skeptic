package dev.joao.skeptic.reviewfile.lint;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Runs the code-review skill's {@code review_lint.py} script over a review file.
 *
 * <p>The skill directory is injected and must contain {@code scripts/review_lint.py}. All calls use
 * {@code ProcessRunner} with argument arrays and a timeout. See DESIGN §7.7 steps 2 and 3.
 */
public final class ReviewLint {
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path skillDirectory;
    private final ProcessRunner processRunner;

    public ReviewLint(Path skillDirectory, ProcessRunner processRunner) {
        this.skillDirectory = skillDirectory;
        this.processRunner = processRunner;
    }

    /**
     * Lints a review file.
     *
     * @param file the review file to lint
     * @param pr the pull request number
     * @param skillVersion the skill version date
     * @param previous the previous version of the file for history checks, or empty to use {@code
     *     --no-previous}
     * @return the lint result with outcome, violations and raw output
     */
    public LintResult lint(Path file, PrNumber pr, LocalDate skillVersion, Optional<Path> previous) {
        Path linterScript = skillDirectory.resolve("scripts/review_lint.py");

        List<String> command = new ArrayList<>();
        command.add("python3");
        command.add(linterScript.toAbsolutePath().toString());
        command.add(file.toAbsolutePath().toString());
        command.add("--pr");
        command.add(String.valueOf(pr.value()));
        command.add("--skill-version");
        command.add(skillVersion.toString());

        if (previous.isPresent()) {
            command.add("--previous");
            command.add(previous.get().toAbsolutePath().toString());
        } else {
            command.add("--no-previous");
        }

        command.add("--json");

        ProcessSpec spec = ProcessSpec.of(command).timeout(TIMEOUT).build();

        ProcessResult result = processRunner.run(spec);
        String stdoutText = result.stdoutText();
        String stderrText = result.stderrText();
        String rawOutput = buildRawOutput(stdoutText, stderrText, result.exitCode());

        if (result.timedOut()) {
            return LintResult.linterError("Linter timed out after " + TIMEOUT.toSeconds() + " seconds\n" + rawOutput);
        }

        if (result.exitCode() == 2) {
            return LintResult.linterError("Linter failed to start (exit code 2)\n" + rawOutput);
        }

        List<LintViolation> violations;
        try {
            violations = parseViolations(stdoutText);
        } catch (Exception e) {
            return LintResult.linterError("Linter produced non-JSON output\n" + rawOutput);
        }

        if (result.exitCode() == 0) {
            return LintResult.passed(violations, rawOutput);
        } else if (result.exitCode() == 1 && !violations.isEmpty()) {
            return LintResult.failed(violations, rawOutput);
        } else {
            return LintResult.linterError("Unexpected linter state: exit " + result.exitCode() + ", "
                    + violations.size() + " violations\n" + rawOutput);
        }
    }

    private List<LintViolation> parseViolations(String json) throws IOException {
        JsonNode root = MAPPER.readTree(json);
        if (!root.isArray()) {
            throw new IOException("Expected JSON array");
        }

        List<LintViolation> violations = new ArrayList<>();
        for (JsonNode item : root) {
            if (!item.has("code") || !item.has("message")) {
                continue;
            }

            String code = item.get("code").asString();
            String message = item.get("message").asString();
            String severity = item.has("severity") ? item.get("severity").asString() : "E";

            Optional<Integer> line = Optional.empty();
            if (item.has("line") && !item.get("line").isNull()) {
                line = Optional.of(item.get("line").asInt());
            }

            violations.add(new LintViolation(code, severity, line, message));
        }

        return violations;
    }

    private String buildRawOutput(String stdout, String stderr, int exitCode) {
        StringBuilder sb = new StringBuilder();
        if (!stdout.isEmpty()) {
            sb.append(stdout);
            if (!stdout.endsWith("\n")) {
                sb.append("\n");
            }
        }
        if (!stderr.isEmpty()) {
            if (sb.length() > 0) {
                sb.append("\n");
            }
            sb.append("stderr:\n").append(stderr);
            if (!stderr.endsWith("\n")) {
                sb.append("\n");
            }
        }
        sb.append("\nexit code: ").append(exitCode);
        return sb.toString();
    }
}
