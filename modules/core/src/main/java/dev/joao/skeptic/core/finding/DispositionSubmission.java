package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;

/** Input of the {@code submit_disposition} tool. */
public record DispositionSubmission(FindingFileId id, Disposition disposition, String rationale) {}
