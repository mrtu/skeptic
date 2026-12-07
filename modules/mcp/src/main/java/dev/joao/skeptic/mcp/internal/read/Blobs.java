package dev.joao.skeptic.mcp.internal.read;

import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Optional;

/**
 * Reads a blob only when it is within a size limit, so a large file committed by the PR is refused before its
 * bytes are loaded (wave 2a review, MCP-1 M1). The one place the tools read file content.
 */
public final class Blobs {
    /** Largest blob any tool reads, 2 MiB. */
    public static final int MAX_BYTES = 2 * 1024 * 1024;

    private Blobs() {}

    /** What a path holds at a commit. */
    public sealed interface Blob {
        record Missing() implements Blob {}

        record TooLarge(long bytes) implements Blob {}

        /** The blob's bytes, owned by the caller. */
        final class Content implements Blob {
            private final byte[] bytes;

            Content(byte[] bytes) {
                this.bytes = bytes;
            }

            public byte[] bytes() {
                return bytes;
            }
        }
    }

    /** The blob at {@code commit:path}, read only when it has at most {@code limit} bytes. */
    public static Blob read(GitObjects git, CommitSha commit, RepoPath path, long limit) {
        Optional<Long> size = SizeLookup.size(git, commit, path);
        if (size.isPresent() && size.get() > limit) {
            return new Blob.TooLarge(size.get());
        }
        Optional<byte[]> bytes = git.blob(commit, path);
        if (bytes.isEmpty()) {
            return new Blob.Missing();
        }
        if (bytes.get().length > limit) {
            return new Blob.TooLarge(bytes.get().length);
        }
        return new Blob.Content(bytes.get());
    }
}
