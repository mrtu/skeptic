package dev.joao.skeptic.index.internal.extract;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Holds one unit's facts until its extraction finishes, so a unit that fails part way leaves nothing behind. The
 * facts are replayed to the real sink in the order they came.
 */
final class UnitBuffer implements FactSink {

    private final List<Consumer<FactSink>> facts = new ArrayList<>();

    @Override
    public void symbol(SymbolFact fact, int startColumn, int endColumn) {
        facts.add(sink -> sink.symbol(fact, startColumn, endColumn));
    }

    @Override
    public void reference(ReferenceFact fact) {
        facts.add(sink -> sink.reference(fact));
    }

    @Override
    public void override(SymbolId symbol, SymbolId overridden) {
        facts.add(sink -> sink.override(symbol, overridden));
    }

    @Override
    public void entryPoint(EntryPointFact fact) {
        facts.add(sink -> sink.entryPoint(fact));
    }

    @Override
    public void compileError(RepoPath path, int line, String message) {
        facts.add(sink -> sink.compileError(path, line, message));
    }

    void replayTo(FactSink sink) {
        facts.forEach(fact -> fact.accept(sink));
    }
}
