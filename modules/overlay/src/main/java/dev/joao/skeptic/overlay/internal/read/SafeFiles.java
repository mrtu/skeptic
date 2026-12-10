package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.model.RepoPath;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import org.jspecify.annotations.Nullable;

/**
 * Reads files under the overlay checkout and nowhere else. A path is resolved through any links, and refused when
 * the real file lies outside the checkout's real root, is not a regular file, or is larger than the limit.
 */
public final class SafeFiles {
    private final Path root;
    private final long maxBytes;

    public SafeFiles(Path root, long maxBytes) {
        this.root = root.toAbsolutePath().normalize();
        this.maxBytes = maxBytes;
    }

    public Path root() {
        return root;
    }

    /** The outcome of a read. */
    public sealed interface Read permits Missing, Refused, Content {}

    /** No file there. */
    public record Missing() implements Read {}

    /** A file there that is not read, with the reason. */
    public record Refused(String reason) implements Read {}

    /** The bytes of the file, at most the limit. */
    public static final class Content implements Read {
        private final byte[] bytes;

        Content(byte[] bytes) {
            this.bytes = bytes;
        }

        public byte[] bytes() {
            return bytes;
        }
    }

    /** What a file looked like when last checked, to notice changes without reading it. */
    public record Stamp(String state, long modified, long size) {
        static final Stamp ABSENT = new Stamp("absent", 0, 0);
    }

    /** Whether the checkout root is an existing directory. */
    public boolean rootExists() {
        return Files.isDirectory(root);
    }

    public Read read(String relative) {
        Resolved r = resolve(relative);
        Read refusal = r.read();
        if (refusal != null) {
            return refusal;
        }
        // Bounded again here: the file may have grown since its size was checked
        try (InputStream in = Files.newInputStream(r.real())) {
            byte[] bytes = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxBytes + 1));
            if (bytes.length > maxBytes) {
                return new Refused("larger than " + maxBytes + " bytes");
            }
            return new Content(bytes);
        } catch (IOException e) {
            return new Refused("unreadable: " + e.getClass().getSimpleName());
        }
    }

    /** The file's modification time and size, or a marker for a missing or refused file. Never reads content. */
    public Stamp stamp(String relative) {
        Resolved r = resolve(relative);
        Read read = r.read();
        if (read instanceof Missing) {
            return Stamp.ABSENT;
        }
        BasicFileAttributes attrs = r.attributes();
        if (attrs == null) {
            return new Stamp("refused:" + (read instanceof Refused refused ? refused.reason() : ""), 0, 0);
        }
        return new Stamp(
                read == null ? "file" : "refused", attrs.lastModifiedTime().toMillis(), attrs.size());
    }

    /** A path checked against the root. {@code read} is null when the file may be read. */
    private record Resolved(
            @Nullable Read read, Path real, @Nullable BasicFileAttributes attributes) {}

    private Resolved resolve(String relative) {
        try {
            RepoPath.of(relative);
        } catch (IllegalArgumentException e) {
            return new Resolved(new Refused("not a relative path"), root, null);
        }
        Path path = root.resolve(relative).normalize();
        if (!path.startsWith(root)) {
            return new Resolved(new Refused("outside the overlay checkout"), root, null);
        }
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return new Resolved(new Missing(), path, null);
        }
        Path real;
        Path realRoot;
        try {
            realRoot = root.toRealPath();
            real = path.toRealPath();
        } catch (IOException e) {
            return new Resolved(new Refused("a link that leads nowhere"), path, null);
        }
        if (!real.startsWith(realRoot)) {
            return new Resolved(new Refused("a link out of the overlay checkout"), path, null);
        }
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(real, BasicFileAttributes.class);
        } catch (IOException e) {
            return new Resolved(new Refused("unreadable: " + e.getClass().getSimpleName()), real, null);
        }
        if (!attrs.isRegularFile()) {
            return new Resolved(new Refused("not a regular file"), real, attrs);
        }
        if (attrs.size() > maxBytes) {
            return new Resolved(new Refused("larger than " + maxBytes + " bytes"), real, attrs);
        }
        return new Resolved(null, real, attrs);
    }
}
