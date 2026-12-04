package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.RepoPath;

/**
 * A match from {@code git grep}.
 *
 * @param path file path
 * @param line 1-based line number
 * @param text matched line text
 */
public record GrepMatch(RepoPath path, int line, String text) {}
