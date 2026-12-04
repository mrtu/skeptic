package dev.joao.skeptic.reviewfile;

/**
 * The level-1 title heading of the review file, in the form {@code # PR #<N> Review - <title>}.
 *
 * @param rawText the complete title line including the leading {@code #} and any trailing whitespace
 */
public record TitleBlock(String rawText) implements Block {
    public TitleBlock {
        if (rawText == null) {
            throw new IllegalArgumentException("rawText cannot be null");
        }
    }
}
