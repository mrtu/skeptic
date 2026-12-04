package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;

/**
 * A reference from inside {@code from} to {@code target}, as the source states it. Dispatch expansion to
 * overrides is done by {@code CodeIntel}, not stored here.
 *
 * @param line 1-based
 * @param column 1-based
 */
public record ReferenceFact(
        SymbolId from,
        SymbolId target,
        ReferenceKind kind,
        RepoPath path,
        int line,
        int column,
        Confidence confidence) {}
