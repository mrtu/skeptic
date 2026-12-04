package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;

/**
 * An anchor as submitted. The commit follows from the side and the scope.
 *
 * @param quotedText the exact lines, joined with {@code \n}, which must match the file at that commit
 */
public record AnchorInput(Side side, RepoPath path, LineRange lines, String quotedText, AnchorRole role) {}
