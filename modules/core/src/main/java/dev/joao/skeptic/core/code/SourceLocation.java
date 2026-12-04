package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;

/** Where something is in the source at a commit. */
public record SourceLocation(RepoPath path, LineRange lines) {}
