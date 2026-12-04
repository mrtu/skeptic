package dev.joao.skeptic.reviewfile;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;

/**
 * One row in a disposition table, giving the disposition and rationale for a finding ID in a
 * particular review pass.
 *
 * @param id          the finding ID
 * @param disposition the disposition such as Open, Fixed, Not relevant, Voided or Regressed
 * @param rationale   the rationale text explaining the disposition
 */
public record DispositionRow(FindingFileId id, Disposition disposition, String rationale) {
    public DispositionRow {
        if (id == null || disposition == null || rationale == null) {
            throw new IllegalArgumentException("id, disposition and rationale cannot be null");
        }
    }
}
