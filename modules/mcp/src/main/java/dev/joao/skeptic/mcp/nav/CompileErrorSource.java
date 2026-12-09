package dev.joao.skeptic.mcp.nav;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.List;
import java.util.Optional;

/**
 * The earlier local form of {@link dev.joao.skeptic.core.code.CompileErrorSource}, without a path, kept so code written
 * against it still compiles until it moves to the {@code core.code} port. An implementation that can read one file's
 * errors overrides {@link #errors(CommitSha, Optional, int)} as well. The default reads every error and keeps the
 * path's, which is right but no cheaper.
 */
@FunctionalInterface
public interface CompileErrorSource extends dev.joao.skeptic.core.code.CompileErrorSource {
    /**
     * At most {@code limit} errors of the commit's ready index run, by path then line.
     *
     * @param limit at least 1
     */
    List<CompileError> errors(CommitSha commit, int limit);

    @Override
    default List<CompileError> errors(CommitSha commit, Optional<RepoPath> path, int limit) {
        if (path.isEmpty()) {
            return errors(commit, limit);
        }
        return errors(commit, Integer.MAX_VALUE).stream()
                .filter(e -> e.path().equals(path.get()))
                .limit(limit)
                .toList();
    }
}
