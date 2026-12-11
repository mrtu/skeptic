package dev.joao.skeptic.index;

import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes the files an index run reads, every {@code .java} file, every {@code .graphqls} and {@code .graphql} schema file for the entry
 * point check and {@code maven_install.json}, from git objects into an empty directory. A lighter alternative to a full checkout of the commit (DESIGN §9.1): nothing touches the main
 * clone's working tree, and nothing else of the commit is written.
 */
public final class SourceExport {

    private SourceExport() {}

    /**
     * Returns the number of files written.
     *
     * @throws IllegalStateException when the listing has no {@code .java} file, or a listed {@code .java} or
     *     schema file cannot be read.
     *     {@link GitObjects#files} answers an empty list when {@code git ls-tree} fails or times out, and an index
     *     of nothing would read as a commit without callers (I-7)
     */
    public static int export(GitObjects git, CommitSha commit, Path dir) {
        List<RepoPath> sources = git.files(commit, "**/*.java");
        if (sources.isEmpty()) {
            throw new IllegalStateException("No .java files listed at " + commit.shortHex()
                    + ": the listing failed, or the commit has no Java to index.");
        }
        List<RepoPath> listed = new ArrayList<>(sources);
        listed.addAll(git.files(commit, "**/*.graphqls"));
        listed.addAll(git.files(commit, "**/*.graphql"));
        int written = 0;
        for (RepoPath path : listed) {
            if (write(git, commit, path, dir) == 0) {
                throw new IllegalStateException("Cannot read " + path + " at " + commit.shortHex() + ".");
            }
            written++;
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
