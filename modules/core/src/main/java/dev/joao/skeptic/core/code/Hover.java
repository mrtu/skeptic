package dev.joao.skeptic.core.code;

import java.util.Optional;

/** What the UI shows on hover over a symbol use. */
public record Hover(SymbolFact symbol, String signature, Optional<String> javadoc) {}
