package dev.joao.skeptic.index;

import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Writes the files an index run reads, every {@code .java} file and {@code maven_install.json}, from git objects into
 * an empty directory. A lighter alternative to a full checkout of the commit (DESIGN §9.1): nothing touches the main
 * clone's working tree, and nothing else of the commit is written.
 */
public final class SourceExport {

    private SourceExport() {}

    /** Returns the number of files written. */
    public static int export(GitObjects git, CommitSha commit, Path dir) {
        int written = 0;
        for (RepoPath path : git.files(commit, "**/*.java")) {
            written += write(git, commit, path, dir);
        }
        written += write(git, commit, RepoPath.of("maven_install.json"), dir);
        return written;
    }

    private static int write(GitObjects git, CommitSha commit, RepoPath path, Path dir) {
        // RepoPath has no empty, "." or ".." segment, so the target stays inside dir
        Path target = dir.resolve(path.value()).normalize();
        if (!target.startsWith(dir.normalize())) {
            throw new IllegalArgumentException("Path escapes the export directory: " + path);
        }
        return git.blob(commit, path)
                .map(bytes -> {
                    try {
                        Files.createDirectories(target.getParent());
                        Files.write(target, bytes);
                        return 1;
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                })
                .orElse(0);
    }
}
