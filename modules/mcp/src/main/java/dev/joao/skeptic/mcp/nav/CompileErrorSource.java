package dev.joao.skeptic.mcp.nav;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.List;

/**
 * The compile errors the Java index recorded for one commit, for the {@code compile_errors} tool. A local port
 * until {@code core.code} has one: the app adapts {@code index.IndexStore#compileErrors} to it. Only asked about
 * commits whose index is {@code READY}.
 */
@FunctionalInterface
public interface CompileErrorSource {
    /**
     * At most {@code limit} errors of the commit's ready index run, by path then line.
     *
     * @param limit at least 1
     */
    List<CompileErrorSource.CompileError> errors(CommitSha commit, int limit);

    /**
     * One compile error.
     *
     * @param line 1-based
     */
    record CompileError(RepoPath path, int line, String message) {}
}
