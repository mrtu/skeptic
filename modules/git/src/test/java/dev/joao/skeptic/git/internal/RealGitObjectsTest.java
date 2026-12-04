package dev.joao.skeptic.git.internal;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.GitContract;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.git.GitModule;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link RealGitObjects} against the {@link GitContract}.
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

            return new Built(module.objects(repoPath), module.diffs(repoPath), module.lines(repoPath), shas);
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(e);
        }
    }
}
