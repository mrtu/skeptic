package dev.joao.skeptic.core.code;

/**
 * The position range of a symbol's name in its declaration, for go-to-definition from a use site.
 *
 * @param line 1-based line number
 * @param column 1-based start column
 * @param endColumn 1-based end column (exclusive)
 */
public record NamePosition(int line, int column, int endColumn) {}
