package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;

/**
 * A blame result for a range of lines.
 *
 * @param commit commit that last modified these lines
 * @param author author of that commit
 * @param lines line range (1-based, inclusive)
 */
public record BlameLine(CommitSha commit, String author, LineRange lines) {}
