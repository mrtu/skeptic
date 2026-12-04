package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;

/**
 * A reference from inside {@code from} to {@code target}, as the source states it. Dispatch expansion to
 * overrides is done by {@code CodeIntel}, not stored here.
 *
 * @param line 1-based start line
 * @param column 1-based start column
 * @param endLine 1-based end line
 * @param endColumn 1-based end column (exclusive)
 */
public record ReferenceFact(
        SymbolId from,
        SymbolId target,
        ReferenceKind kind,
        RepoPath path,
        int line,
        int column,
        int endLine,
        int endColumn,
        Confidence confidence) {}
