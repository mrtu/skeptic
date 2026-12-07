package dev.joao.skeptic.mcp.internal.read;

import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Optional;
import java.util.OptionalLong;

/** Blob sizes through {@link GitObjects#blobSize}, which reads only the object header. */
public final class SizeLookup {
    private SizeLookup() {}

    public static Optional<Long> size(GitObjects git, CommitSha commit, RepoPath path) {
        OptionalLong size = git.blobSize(commit, path);
        return size.isPresent() ? Optional.of(size.getAsLong()) : Optional.empty();
    }
}
