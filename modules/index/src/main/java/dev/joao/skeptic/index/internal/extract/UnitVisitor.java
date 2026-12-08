package dev.joao.skeptic.index.internal.extract;

/**
 * The extension point for facts beyond declarations and references, such as entry points (IDX-2). The indexer
 * calls every registered visitor once per source compilation unit, inside JDT's {@code acceptAST}, after the core
 * extraction and while bindings are still live. A visitor must not keep the unit or any binding after it returns,
 * because the indexer drops each unit to stay within its memory budget.
 *
 * <p>Visitors write through {@link UnitContext#sink()} and name symbols with {@link SymbolIds}, so their ids match
 * the declarations the core extraction stored. Register new visitors in {@link UnitVisitors#defaults()}.
 */
@FunctionalInterface
public interface UnitVisitor {
    void visit(UnitContext context);
}
