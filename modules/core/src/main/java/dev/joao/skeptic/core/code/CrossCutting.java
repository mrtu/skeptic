package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Set;

/**
 * A symbol that applies to many entry points at once, so a change to it is reported as affecting all of them instead
 * of traced through the wiring that registers it (DESIGN §6.4, §9.5). Cross-cutting are: an entry point the index
 * marked {@link EntryPointFact#crossCutting()} (servlet filters, error handlers), a method named by any entry point's
 * {@code detail.wrapper} (a GraphQL wrapper such as {@code CommonFetchers#sync}), and a lambda or an anonymous class's
 * method inside one of them.
 *
 * @param symbol the wrapper, filter or handler, also when the symbol asked about is a lambda inside it
 * @param kind what makes it cross-cutting
 * @param wraps how many entry points it applies to: for a wrapper the entry points naming it, for a filter or an error
 *     handler every REST and GraphQL entry point, since URL patterns and exception types are not modelled
 * @param wrappedKinds the kinds of those entry points
 * @param sample a few of them, by display name, at most {@link #SAMPLE}
 * @param note one sentence on what the count means, for people and the agent
 */
public record CrossCutting(
        SymbolId symbol,
        Kind kind,
        int wraps,
        Set<EntryPointKind> wrappedKinds,
        List<EntryPointFact> sample,
        String note) {
    /** The most entry points {@link #sample} lists. */
    public static final int SAMPLE = 10;

    /** What makes a symbol cross-cutting. */
    public enum Kind {
        /** A method named by entry points' {@code detail.wrapper}, such as {@code sync} or {@code async}. */
        GRAPHQL_WRAPPER,
        /** A {@code SERVLET_FILTER} entry point marked cross-cutting. */
        SERVLET_FILTER,
        /** An {@code ERROR_HANDLER} entry point marked cross-cutting. */
        ERROR_HANDLER,
        /** An entry point of another kind the index marked cross-cutting. */
        OTHER
    }

    public CrossCutting {
        if (wraps < 0) {
            throw new IllegalArgumentException("wraps must not be negative: " + wraps);
        }
        wrappedKinds = Set.copyOf(wrappedKinds);
        sample = List.copyOf(sample);
    }
}
