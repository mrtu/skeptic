package dev.joao.skeptic.reviewfile.lint;

import java.util.List;

/**
 * The result of running the review linter over a review file.
 *
 * @param outcome whether the linter ran successfully, failed with violations, or could not run
 * @param violations the list of violations found, empty when the outcome is {@code PASSED} or {@code
 *     LINTER_ERROR}
 * @param rawOutput the complete output from the linter, for use in repair prompts
 */
public record LintResult(Outcome outcome, List<LintViolation> violations, String rawOutput) {
    public LintResult {
        violations = List.copyOf(violations);
        // A pass can still carry warnings, for example R015 for a bare basename in Where
        if (outcome == Outcome.PASSED && violations.stream().anyMatch(LintViolation::isError)) {
            throw new IllegalArgumentException("PASSED outcome must have no errors");
        }
        if (outcome == Outcome.FAILED && violations.isEmpty()) {
            throw new IllegalArgumentException("FAILED outcome must have violations");
        }
        if (outcome == Outcome.LINTER_ERROR && !violations.isEmpty()) {
            throw new IllegalArgumentException("LINTER_ERROR outcome must have no violations");
        }
    }

    public enum Outcome {
        /** The file passes all linter rules. */
        PASSED,
        /** The file fails one or more linter rules. */
        FAILED,
        /**
         * The linter could not run, for example because Python is missing, the linter produced
         * non-JSON output, or the process timed out. Never treat this as a pass.
         */
        LINTER_ERROR
    }

    public static LintResult passed(String rawOutput) {
        return new LintResult(Outcome.PASSED, List.of(), rawOutput);
    }

    public static LintResult passed(List<LintViolation> warnings, String rawOutput) {
        return new LintResult(Outcome.PASSED, warnings, rawOutput);
    }

    public static LintResult failed(List<LintViolation> violations, String rawOutput) {
        return new LintResult(Outcome.FAILED, violations, rawOutput);
    }

    public static LintResult linterError(String rawOutput) {
        return new LintResult(Outcome.LINTER_ERROR, List.of(), rawOutput);
    }

    public boolean passed() {
        return outcome == Outcome.PASSED;
    }
}
