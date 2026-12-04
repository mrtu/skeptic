package dev.joao.skeptic.git.internal;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.GitContract;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.git.GitModule;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link RealGitObjects} against the {@link GitContract}. Diffs and line mapping are out of
 * scope for GIT-1 (see GIT-2).
 */
class RealGitObjectsTest extends GitContract {
    @TempDir
    Path tempDir;

    @Override
    protected Built build(RepoSpec spec) {
        try {
            Path repoPath = tempDir.resolve("test-repo-" + System.nanoTime());
            Map<String, CommitSha> shas = RepoBuilder.at(repoPath).build(spec);

            GitModule module = new GitModule(ProcessRunners.jdk());

            // Stubs for DiffSource and LineMapper - not implemented in GIT-1
            DiffSource stubDiffs = (base, head) -> {
                throw new UnsupportedOperationException("diffs not in GIT-1");
            };

            LineMapper stubMapper = (path, range, from, to) -> {
                throw new UnsupportedOperationException("line mapping not in GIT-1");
            };

            return new Built(module.objects(repoPath), stubDiffs, stubMapper, shas);
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    protected boolean supportsDiffs() {
        return false;
    }
}
