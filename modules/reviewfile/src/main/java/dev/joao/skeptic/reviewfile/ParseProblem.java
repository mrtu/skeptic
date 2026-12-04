package dev.joao.skeptic.reviewfile;

/**
 * A problem encountered while parsing a review file, such as a malformed finding ID or an
 * unparseable date.
 *
 * @param line    the 1-based line number where the problem was encountered
 * @param message a description of the problem
 */
public record ParseProblem(int line, String message) {
    public ParseProblem {
        if (line < 1) {
            throw new IllegalArgumentException("line must be positive: " + line);
        }
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message cannot be null or blank");
        }
    }
}
