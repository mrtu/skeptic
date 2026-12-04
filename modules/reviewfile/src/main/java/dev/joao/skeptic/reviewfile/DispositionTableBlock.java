package dev.joao.skeptic.reviewfile;

import java.util.List;

/**
 * A disposition table within a log entry, listing the disposition of each finding ID in that
 * review pass.
 *
 * <p>The table has columns for ID, Disposition and Rationale. This block preserves the raw table
 * text and also provides parsed rows.
 *
 * @param rawText the complete markdown table including the header row, separator and all data rows
 * @param rows    parsed disposition rows
 */
public record DispositionTableBlock(String rawText, List<DispositionRow> rows) implements Block {
    public DispositionTableBlock {
        if (rawText == null || rows == null) {
            throw new IllegalArgumentException("rawText and rows cannot be null");
        }
        rows = List.copyOf(rows);
    }
}
