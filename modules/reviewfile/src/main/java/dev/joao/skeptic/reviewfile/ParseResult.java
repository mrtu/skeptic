package dev.joao.skeptic.reviewfile;

import java.util.List;
import java.util.Optional;

/**
 * The result of parsing a review file. Either a successfully parsed {@link ReviewFile} or a list of
 * parse problems.
 *
 * <p>Parse problems do not prevent parsing - the parser will preserve unknown content and continue.
 * However, structural issues such as malformed finding IDs or unparseable dates will be reported.
 *
 * @param file     the parsed review file if parsing succeeded
 * @param problems the list of parse problems encountered, empty if parsing was completely successful
 */
public record ParseResult(Optional<ReviewFile> file, List<ParseProblem> problems) {
    public ParseResult {
        if (file == null || problems == null) {
            throw new IllegalArgumentException("file and problems cannot be null");
        }
        file = Optional.ofNullable(file.orElse(null));
        problems = List.copyOf(problems);
    }

    /** Whether the parse was successful with a valid review file. */
    public boolean isSuccess() {
        return file.isPresent() && problems.isEmpty();
    }

    /** Create a successful parse result with no problems. */
    public static ParseResult success(ReviewFile file) {
        return new ParseResult(Optional.of(file), List.of());
    }

    /** Create a successful parse result with warnings. */
    public static ParseResult withWarnings(ReviewFile file, List<ParseProblem> problems) {
        return new ParseResult(Optional.of(file), problems);
    }

    /** Create a failed parse result. */
    public static ParseResult failure(List<ParseProblem> problems) {
        return new ParseResult(Optional.empty(), problems);
    }
}
