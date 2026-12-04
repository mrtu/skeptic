package dev.joao.skeptic.reviewfile;

import java.util.Map;

/**
 * The metadata table block at the start of a review file, containing key information such as the PR
 * number, reviewed commit SHA, base SHA and verdict.
 *
 * <p>The raw text is preserved to enable byte-identical round-trip serialisation. Typed access to
 * specific metadata fields is provided through typed views.
 *
 * @param rawText the complete markdown table including the heading row, separator and all content rows
 * @param rows    parsed key-value pairs from the table, with markdown formatting stripped from values
 */
public record MetadataBlock(String rawText, Map<String, String> rows) implements Block {
    public MetadataBlock {
        if (rawText == null || rows == null) {
            throw new IllegalArgumentException("rawText and rows cannot be null");
        }
        rows = Map.copyOf(rows);
    }
}
