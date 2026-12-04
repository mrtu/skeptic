package dev.joao.skeptic.reviewfile.lint;

import java.util.Optional;

/**
 * A single violation from the review linter.
 *
 * @param ruleId the rule code, for example "R015"
 * @param severity the linter's severity letter: "E" fails the lint, "W" is a warning
 * @param line the line number in the review file where the violation occurs, when available
 * @param message the human-readable message describing the violation
 */
public record LintViolation(String ruleId, String severity, Optional<Integer> line, String message) {
    public LintViolation {
        if (ruleId == null || ruleId.isBlank()) {
            throw new IllegalArgumentException("ruleId must not be blank");
        }
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message must not be blank");
        }
    }

    public static LintViolation of(String ruleId, int line, String message) {
        return new LintViolation(ruleId, "E", Optional.of(line), message);
    }

    public static LintViolation of(String ruleId, String message) {
        return new LintViolation(ruleId, "E", Optional.empty(), message);
    }

    public boolean isError() {
        return "E".equals(severity);
    }
}
