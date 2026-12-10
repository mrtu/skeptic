package dev.joao.skeptic.analyse.changes;

import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.model.RepoPath;

/**
 * A hunk of the diff and the file it belongs to.
 *
 * @param path the file's {@link dev.joao.skeptic.core.git.FileDiff#path() path in the diff}: the head path, or the
 *     base path for a deletion
 */
public record FileHunk(RepoPath path, Hunk hunk) {}
