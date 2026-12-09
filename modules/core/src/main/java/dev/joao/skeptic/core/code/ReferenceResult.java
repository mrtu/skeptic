package dev.joao.skeptic.core.code;

import java.util.List;

/**
 * The references {@link CodeIntel#searchReferences} found.
 *
 * @param references sorted by path then line
 * @param truncated true when the list was cut at the result limit, so more references exist than are listed
 */
public record ReferenceResult(List<ReferenceFact> references, boolean truncated) {
    public ReferenceResult {
        references = List.copyOf(references);
    }
}
