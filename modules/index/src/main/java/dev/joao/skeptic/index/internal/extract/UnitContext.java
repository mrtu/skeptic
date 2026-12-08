package dev.joao.skeptic.index.internal.extract;

import dev.joao.skeptic.core.model.RepoPath;
import org.eclipse.jdt.core.dom.CompilationUnit;

/**
 * One bound compilation unit, as {@link UnitVisitor}s see it.
 *
 * @param unit the unit with live bindings, valid only during the visit
 * @param path the file's path in the repository
 * @param source the file's text, for positions and snippets
 * @param sink where facts go
 */
public record UnitContext(CompilationUnit unit, RepoPath path, String source, FactSink sink) {

    /** The 1-based line of a source offset. */
    public int line(int offset) {
        return unit.getLineNumber(offset);
    }

    /** The 1-based column of a source offset. */
    public int column(int offset) {
        return unit.getColumnNumber(offset) + 1;
    }
}
