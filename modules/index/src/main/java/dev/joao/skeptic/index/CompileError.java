package dev.joao.skeptic.index;

import dev.joao.skeptic.core.model.RepoPath;

/** A compile error JDT reported while binding a commit. {@code line} is 1-based. */
public record CompileError(RepoPath path, int line, String message) {}
