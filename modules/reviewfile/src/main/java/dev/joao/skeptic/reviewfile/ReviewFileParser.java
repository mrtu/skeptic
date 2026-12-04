package dev.joao.skeptic.reviewfile;

import dev.joao.skeptic.reviewfile.internal.ReviewFileParserImpl;
import java.nio.file.Path;

/**
 * Parser for review files produced by the {@code /code-review} skill.
 *
 * <p>The parser preserves all content byte-for-byte, including unknown sections, trailing
 * whitespace and line endings, to enable round-trip serialisation. Parse problems are returned as a
 * {@link ParseResult} rather than throwing exceptions.
 */
public interface ReviewFileParser {

    /**
     * Parse a review file from bytes.
     *
     * @param bytes the complete file content as bytes
     * @return the parse result, either successful or with problems
     */
    ParseResult parse(byte[] bytes);

    /**
     * Parse a review file from a path.
     *
     * @param path the file path to read
     * @return the parse result, either successful or with problems
     */
    ParseResult parse(Path path);

    /**
     * Create a new parser instance.
     *
     * @return a new parser
     */
    static ReviewFileParser create() {
        return new ReviewFileParserImpl();
    }
}
