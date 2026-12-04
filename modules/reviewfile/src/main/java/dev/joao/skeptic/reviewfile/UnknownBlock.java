package dev.joao.skeptic.reviewfile;

/**
 * A block of unknown or unrecognised content. This preserves sections and content that are not
 * handled by the structured parser, ensuring round-trip serialisation is byte-identical even for
 * files with unexpected structure.
 *
 * @param rawText the complete content of this block, preserving all whitespace and line endings
 */
public record UnknownBlock(String rawText) implements Block {
    public UnknownBlock {
        if (rawText == null) {
            throw new IllegalArgumentException("rawText cannot be null");
        }
    }
}
