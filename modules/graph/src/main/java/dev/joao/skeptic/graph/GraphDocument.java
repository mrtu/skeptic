package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The graph export of one commit under one scope, format {@code skeptic-graph} version 1 (GRF-3). The JSON form and
 * its schema are in {@code modules/graph/README.md}. Written and read by {@link GraphExport}.
 *
 * @param generatedBy {@code Skeptic <version>}
 * @param skipped the symbols, edges and entry points left out because an id they need is not in the format's id form
 *     (a synthetic id of a broken unit, say). Zero on a normal index
 */
public record GraphDocument(
        CommitSha commit,
        ExportScope scope,
        Instant generatedAt,
        String generatedBy,
        List<Symbol> symbols,
        List<Edge> edges,
        List<EntryPoint> entryPoints,
        int skipped) {

    public GraphDocument {
        symbols = List.copyOf(symbols);
        edges = List.copyOf(edges);
        entryPoints = List.copyOf(entryPoints);
        if (skipped < 0) {
            throw new IllegalArgumentException("skipped must not be negative: " + skipped);
        }
    }

    /**
     * A declaration under the scope.
     *
     * @param name the simple name, {@code <init>} for a constructor, empty for an anonymous class
     * @param enclosing the declaration around this one
     * @param overrides methods only: the methods this one directly overrides, library methods included, sorted
     * @param parameterCount methods and constructors only, from the id's erasures
     * @param modifiers sorted
     */
    public record Symbol(
            SymbolId id,
            SymbolKind kind,
            String name,
            RepoPath file,
            LineRange lines,
            Optional<SymbolId> enclosing,
            List<SymbolId> overrides,
            Optional<Integer> parameterCount,
            List<String> modifiers) {
        public Symbol {
            overrides = List.copyOf(overrides);
            modifiers = List.copyOf(modifiers);
        }
    }

    /** How sure an edge is. */
    public enum Resolution {
        /** Bound by JDT. */
        RESOLVED,
        /** A possible call to an override of the static target, which {@code via} names. */
        DISPATCH,
        /** Matched by name only. */
        NAME;

        /** The wire form: {@code resolved}, {@code dispatch} or {@code name}. */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * A reference whose source is declared under the scope. Its target may lie outside it.
     *
     * @param to a symbol id, or {@code ?#name(argCount)} for an unresolved call
     * @param via for a dispatch edge the static target the call names, for a wrapper edge the wrapper it passes
     *     through
     * @param crossCutting the edge starts in, ends in or passes through a cross-cutting symbol (GRF-2)
     */
    public record Edge(
            SymbolId from,
            SymbolId to,
            ReferenceKind kind,
            Resolution resolution,
            int line,
            Optional<SymbolId> via,
            boolean crossCutting) {}

    /**
     * An entry point whose symbol is declared under the scope.
     *
     * @param detail IDX-2's detail keys, sorted
     */
    public record EntryPoint(
            SymbolId symbol, EntryPointKind kind, String display, boolean crossCutting, Map<String, String> detail) {
        public EntryPoint {
            detail = Collections.unmodifiableSortedMap(new TreeMap<>(detail));
        }
    }
}
