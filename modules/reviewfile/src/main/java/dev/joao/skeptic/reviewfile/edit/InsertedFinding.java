package dev.joao.skeptic.reviewfile.edit;

import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.reviewfile.ReviewFile;

/**
 * The result of inserting a finding.
 *
 * @param file the edited file
 * @param id the id assigned to the new finding, the next free number for its letter
 */
public record InsertedFinding(ReviewFile file, FindingFileId id) {}
