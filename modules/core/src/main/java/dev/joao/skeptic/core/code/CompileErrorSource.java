package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.List;
import java.util.Optional;

/**
 * The compile errors the Java index recorded for one commit (DESIGN §9), for the {@code compile_errors} tool.
 * Implementation: the app over {@code index.IndexStore#compileErrors}. Only asked about commits whose index is
 * {@code READY}.
 */
public interface CompileErrorSource {
    /**
     * At most {@code limit} errors of the commit's ready index run, by path then line. With a path, only that file's
     * errors are read, so a file late in the order is answered however many errors other files have.
     *
     * @param limit at least 1
     */
    List<CompileError> errors(CommitSha commit, Optional<RepoPath> path, int limit);

    /**
     * One compile error.
     *
     * @param line 1-based
     */
    record CompileError(RepoPath path, int line, String message) {}
}
