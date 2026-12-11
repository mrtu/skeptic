package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryDetail;
import dev.joao.skeptic.index.internal.extract.FactSink;
import java.util.ArrayList;
import java.util.List;

/**
 * Passes every fact on to a sink and keeps the GraphQL fetchers it sees, for the schema check after the bind. It sees
 * only the facts a unit kept, since the extractor replays a unit's facts once its extraction succeeded.
 */
public final class EntryPointTap implements FactSink {

    private final FactSink sink;
    private final List<SchemaCheck.Registration> registrations = new ArrayList<>();

    public EntryPointTap(FactSink sink) {
        this.sink = sink;
    }

    /** The GraphQL fetchers recorded so far, in order. */
    public List<SchemaCheck.Registration> registrations() {
        return List.copyOf(registrations);
    }

    @Override
    public void symbol(SymbolFact fact, int startColumn, int endColumn) {
        sink.symbol(fact, startColumn, endColumn);
    }

    @Override
    public void reference(ReferenceFact fact) {
        sink.reference(fact);
    }

    @Override
    public void override(SymbolId symbol, SymbolId overridden) {
        sink.override(symbol, overridden);
    }

    @Override
    public void entryPoint(EntryPointFact fact) {
        sink.entryPoint(fact);
        if (isGraphQl(fact.kind())) {
            String type = fact.detail().get(EntryDetail.TYPE);
            String field = fact.detail().get(EntryDetail.FIELD);
            String at = fact.detail().getOrDefault(EntryDetail.AT, "");
            int colon = at.lastIndexOf(':');
            if (type != null && field != null && colon > 0) {
                registrations.add(new SchemaCheck.Registration(
                        type,
                        field,
                        fact.symbol(),
                        RepoPath.of(at.substring(0, colon)),
                        Integer.parseInt(at.substring(colon + 1))));
            }
        }
    }

    @Override
    public void compileError(RepoPath path, int line, String message) {
        sink.compileError(path, line, message);
    }

    private static boolean isGraphQl(EntryPointKind kind) {
        return kind == EntryPointKind.GRAPHQL_QUERY
                || kind == EntryPointKind.GRAPHQL_MUTATION
                || kind == EntryPointKind.GRAPHQL_FIELD;
    }
}
