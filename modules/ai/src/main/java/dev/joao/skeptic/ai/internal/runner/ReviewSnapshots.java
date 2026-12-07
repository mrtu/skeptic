package dev.joao.skeptic.ai.internal.runner;

import dev.joao.skeptic.ai.runner.RunOutcome;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Copies the review files of {@code work/review} into {@code control/review-snapshot} when {@code claude} ends
 * (security review of AI-4, A4 and A6, wave 3 review F4-5).
 *
 * <p>Nothing is reached through a path the agent could swap after a check. {@code work} is opened once and must be
 * the directory that was there without following links (same file key), {@code review} is opened relative to it with
 * {@code O_NOFOLLOW}, and each file is read and checked relative to {@code review}, also with {@code O_NOFOLLOW}, its
 * size and bytes from that one channel. A directory or file swapped for a link is refused, never followed. The
 * regular-file check before the open keeps a FIFO from blocking the open. Every entry that is not copied is reported
 * with its reason, and a directory that can't be read safely is reported as {@code *}.
 */
public final class ReviewSnapshots {
    /** The largest review file that is copied. */
    public static final long MAX_REVIEW_BYTES = 4L * 1024 * 1024;

    /** The name reported when the review directory itself is refused. */
    static final String ALL = "*";

    /**
     * Called before each open, so a test can swap a path in that window: with the review directory before it and
     * {@code work} are opened, then with each file after its regular-file check.
     */
    @FunctionalInterface
    public interface BeforeOpen {
        void accept(Path path) throws IOException;

        BeforeOpen NONE = path -> {};
    }

    /** What was copied and what was skipped. */
    public record Result(List<RunOutcome.ReviewSnapshot> copies, List<RunOutcome.SkippedReview> skipped) {
        public Result {
            copies = List.copyOf(copies);
            skipped = List.copyOf(skipped);
        }
    }

    private ReviewSnapshots() {}

    public static Result take(Path from, Path to, BeforeOpen beforeOpen) throws IOException {
        Path absolute = from.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        Path name = absolute.getFileName();
        if (parent == null || name == null) {
            throw new IOException("the review directory has no parent: " + from);
        }
        if (Files.isSymbolicLink(absolute)) {
            return refused("the review directory is a symbolic link, not followed");
        }
        if (!Files.isDirectory(absolute, LinkOption.NOFOLLOW_LINKS)) {
            return new Result(List.of(), List.of());
        }
        BasicFileAttributes parentBefore;
        try {
            parentBefore = Files.readAttributes(parent, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            return refused("cannot read " + parent + ": " + e.getMessage());
        }
        if (!parentBefore.isDirectory()) {
            return refused(parent + " is not a directory, not followed");
        }
        beforeOpen.accept(absolute);
        try (DirectoryStream<Path> parentStream = Files.newDirectoryStream(parent)) {
            if (!(parentStream instanceof SecureDirectoryStream<Path> secureParent)) {
                throw new IOException("this platform has no secure directory streams");
            }
            Object parentKey = secureParent
                    .getFileAttributeView(BasicFileAttributeView.class)
                    .readAttributes()
                    .fileKey();
            if (parentKey == null || !Objects.equals(parentKey, parentBefore.fileKey())) {
                return refused(parent + " changed while it was opened, not followed");
            }
            SecureDirectoryStream<Path> reviews;
            try {
                reviews = secureParent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException e) {
                return refused("the review directory is a link or changed, not followed: " + e);
            }
            try (reviews) {
                return copy(reviews, absolute, to, beforeOpen);
            }
        }
    }

    private static Result refused(String reason) {
        return new Result(List.of(), List.of(new RunOutcome.SkippedReview(ALL, reason)));
    }

    private static Result copy(SecureDirectoryStream<Path> reviews, Path from, Path to, BeforeOpen beforeOpen)
            throws IOException {
        List<RunOutcome.ReviewSnapshot> copies = new ArrayList<>();
        List<RunOutcome.SkippedReview> skipped = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Path entry : reviews) {
            Path fileName = entry.getFileName();
            if (fileName != null) {
                names.add(fileName.toString());
            }
        }
        names.sort(null);
        Files.createDirectories(to);
        for (String name : names) {
            Path relative = Path.of(name);
            BasicFileAttributes attributes = reviews.getFileAttributeView(
                            relative, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                    .readAttributes();
            if (!attributes.isRegularFile()) {
                skipped.add(new RunOutcome.SkippedReview(name, kind(attributes)));
                continue;
            }
            beforeOpen.accept(from.resolve(name));
            byte[] bytes;
            try (SeekableByteChannel channel = reviews.newByteChannel(
                    relative, Set.<OpenOption>of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                long size = channel.size();
                if (size > MAX_REVIEW_BYTES) {
                    skipped.add(new RunOutcome.SkippedReview(
                            name, "too large: " + size + " bytes, the limit is " + MAX_REVIEW_BYTES));
                    continue;
                }
                bytes = readAtMost(channel, size);
                if (bytes.length > size) {
                    skipped.add(new RunOutcome.SkippedReview(name, "changed while it was copied"));
                    continue;
                }
            } catch (IOException e) {
                // ELOOP: the file became a link after the check
                skipped.add(new RunOutcome.SkippedReview(name, "cannot open without following links: " + e));
                continue;
            }
            Path copy = to.resolve(name);
            Files.write(copy, bytes);
            copies.add(new RunOutcome.ReviewSnapshot(name, copy, sha256(bytes)));
        }
        return new Result(copies, skipped);
    }

    /** Up to {@code max + 1} bytes, so a file that grew after its size was read is seen. */
    private static byte[] readAtMost(SeekableByteChannel channel, long max) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate((int) max + 1);
        int read = 0;
        while (buffer.hasRemaining() && read >= 0) {
            read = channel.read(buffer);
        }
        byte[] bytes = new byte[buffer.position()];
        buffer.flip().get(bytes);
        return bytes;
    }

    private static String kind(BasicFileAttributes attributes) {
        if (attributes.isSymbolicLink()) {
            return "a symbolic link, not a regular file";
        }
        if (attributes.isDirectory()) {
            return "a directory, not a regular file";
        }
        return "not a regular file";
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
