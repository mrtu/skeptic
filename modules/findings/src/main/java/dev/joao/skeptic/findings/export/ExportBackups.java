package dev.joao.skeptic.findings.export;

import dev.joao.skeptic.core.job.JobId;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Where an export keeps the bytes it replaced (wave M2b review, E-1): {@code <reviews dir>/.skeptic-backups/<review
 * file stem>.<job id>.md}, written before the promotion and removed again when the promotion is refused. The
 * {@value #KEPT} newest backups of each review file are kept. The skill and Skeptic look for review files only at the
 * top of the reviews directory, so nothing reads a backup as a review file.
 */
public final class ExportBackups {
    /** The directory next to the review file. */
    public static final String DIRECTORY = ".skeptic-backups";

    /** How many backups of one review file are kept, newest first by job id. */
    public static final int KEPT = 20;

    private ExportBackups() {}

    /** The backup an export by {@code job} keeps of {@code reviewFile}. */
    public static Path of(Path reviewFile, JobId job) {
        return directory(reviewFile).resolve(stem(reviewFile) + "." + job.value() + ".md");
    }

    /** Writes the backup, then removes the oldest of that file's backups past {@value #KEPT}. */
    public static Path write(Path reviewFile, JobId job, byte[] bytes) {
        Path backup = of(reviewFile, job);
        try {
            Path dir = directory(reviewFile);
            if (Files.isSymbolicLink(dir)) {
                throw new IOException(dir + " is a link, so no backup is written through it");
            }
            Files.createDirectories(dir);
            Files.write(backup, bytes);
            String prefix = stem(reviewFile) + ".";
            List<Path> mine;
            try (Stream<Path> files = Files.list(dir)) {
                mine = files.filter(p -> p.getFileName().toString().startsWith(prefix))
                        .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                        .sorted(Comparator.comparing((Path p) -> p.getFileName().toString())
                                .reversed())
                        .toList();
            }
            for (Path old : mine.subList(Math.min(KEPT, mine.size()), mine.size())) {
                Files.deleteIfExists(old);
            }
            return backup;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Removes the backup of an export that wrote nothing. */
    public static void remove(Path reviewFile, JobId job) {
        try {
            Files.deleteIfExists(of(reviewFile, job));
        } catch (IOException e) {
            // A backup left behind is harmless, and the next exports prune it
        }
    }

    private static Path directory(Path reviewFile) {
        Path parent = reviewFile.toAbsolutePath().getParent();
        if (parent == null) {
            throw new IllegalArgumentException("a review file has a directory: " + reviewFile);
        }
        return parent.resolve(DIRECTORY);
    }

    private static String stem(Path reviewFile) {
        Path name = reviewFile.getFileName();
        String n = name == null ? "review" : name.toString();
        return n.endsWith(".md") ? n.substring(0, n.length() - 3) : n;
    }
}
