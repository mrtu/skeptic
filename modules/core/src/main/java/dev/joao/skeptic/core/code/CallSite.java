package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Optional;

/**
 * One edge of a call tree.
 *
 * @param via for a dispatch edge, the method the source actually calls, e.g. {@code Iface#m()}
 * @param depth 1 for direct callers or callees, 2 for theirs, and so on
 */
public record CallSite(
        SymbolId caller,
        SymbolId callee,
        RepoPath path,
        int line,
        ReferenceKind kind,
        Confidence confidence,
        Optional<SymbolId> via,
        int depth) {}
