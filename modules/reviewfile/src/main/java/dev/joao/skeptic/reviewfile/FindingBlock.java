package dev.joao.skeptic.reviewfile;

import dev.joao.skeptic.core.model.FindingFileId;
import java.util.Map;

/**
 * A finding block within the Findings section, with an ID, title and structured fields such as
 * Where, Raised, Status, What, Failure and Rule.
 *
 * <p>The raw text is preserved for round-trip serialisation. Parsed fields are extracted for typed
 * access.
 *
 * @param id      the finding ID such as {@code 18163-W1}
 * @param rawText the complete finding block including the heading and all field lines
 * @param title   the title portion after the dash in the heading
 * @param fields  parsed field values, with markdown formatting stripped
 */
public record FindingBlock(FindingFileId id, String rawText, String title, Map<String, String> fields)
        implements Block {
    public FindingBlock {
        if (id == null || rawText == null || title == null || fields == null) {
            throw new IllegalArgumentException("id, rawText, title and fields cannot be null");
        }
        fields = Map.copyOf(fields);
    }
}
