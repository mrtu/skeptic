package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.SymbolId;

/** A call graph edge without position, as compared across commits. */
public record Edge(SymbolId from, SymbolId to, ReferenceKind kind) {}
