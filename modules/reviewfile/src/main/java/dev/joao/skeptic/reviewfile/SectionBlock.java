package dev.joao.skeptic.reviewfile;

/**
 * A generic section block with a heading and body content. Used for sections such as Summary, Not
 * verified and Verdict, as well as severity sections like {@code #### Warnings (should fix)}.
 *
 * @param heading the heading line including the leading {@code #} markers and any trailing whitespace
 * @param body    the content following the heading, up to the next heading or end of file, preserving all whitespace and line endings
 */
public record SectionBlock(String heading, String body) implements Block {
    public SectionBlock {
        if (heading == null || body == null) {
            throw new IllegalArgumentException("heading and body cannot be null");
        }
    }
}
