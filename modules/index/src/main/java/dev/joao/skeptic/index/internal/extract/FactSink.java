package dev.joao.skeptic.index.internal.extract;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;

/** Where extraction writes the facts of one commit. Called on the binding thread, one unit at a time. */
public interface FactSink {

    /**
     * A declaration. {@code startColumn} is the 1-based column of the first character of the declaration and
     * {@code endColumn} the 1-based column just after its last character, on {@code fact.location()}'s end line.
     */
    void symbol(SymbolFact fact, int startColumn, int endColumn);

    void reference(ReferenceFact fact);

    /** {@code symbol} directly overrides {@code overridden}. */
    void override(SymbolId symbol, SymbolId overridden);

    void entryPoint(EntryPointFact fact);

    void compileError(RepoPath path, int line, String message);
}
