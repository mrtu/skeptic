package dev.joao.skeptic.ai.internal.runner;

import dev.joao.skeptic.ai.runner.RunOutcome;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Copies the review files of {@code work/review} into {@code control/review-snapshot} when {@code claude} ends
 * (security review of AI-4, A4 and A6).
 *
 * <p>Each file is opened once, with {@code O_NOFOLLOW}, and its size and bytes come from that one channel, so a
 * file swapped for a link after the check is refused rather than followed. The regular-file check before the open
 * keeps a FIFO from blocking the open. Every entry that is not copied is reported with its reason.
 */
public final class ReviewSnapshots {
    /** The largest review file that is copied. */
    public static final long MAX_REVIEW_BYTES = 4L * 1024 * 1024;

    /** Called between the regular-file check and the open, so a test can swap the file in that window. */
    @FunctionalInterface
    public interface BeforeOpen {
        void accept(Path file) throws IOException;

        BeforeOpen NONE = file -> {};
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
        List<RunOutcome.ReviewSnapshot> copies = new ArrayList<>();
        List<RunOutcome.SkippedReview> skipped = new ArrayList<>();
        if (!Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS)) {
            return new Result(copies, skipped);
        }
        List<Path> files;
        try (Stream<Path> list = Files.list(from)) {
            files = list.sorted().toList();
        }
        Files.createDirectories(to);
        for (Path file : files) {
            String name = file.getFileName().toString();
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                skipped.add(new RunOutcome.SkippedReview(name, kind(file)));
                continue;
            }
            beforeOpen.accept(file);
            byte[] bytes;
            try (SeekableByteChannel channel = Files.newByteChannel(
                    file, Set.<OpenOption>of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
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

    private static String kind(Path file) {
        if (Files.isSymbolicLink(file)) {
            return "a symbolic link, not a regular file";
        }
        if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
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
