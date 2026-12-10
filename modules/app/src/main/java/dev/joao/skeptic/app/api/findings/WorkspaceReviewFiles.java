package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ParseResult;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * A PR's review file in the reviews directory ({@code <issue>_pr_<N>_review.md}), as the review job finds it: a
 * regular file, never a link, and exactly one per PR. Its text is untrusted.
 */
@Component
public class WorkspaceReviewFiles {

    /** Review files are a few tens of kilobytes. Anything this big is not one. */
    static final long MAX_BYTES = 4L * 1024 * 1024;

    private final Path reviewsDir;
    private final Lister lister;

    /** Lists a directory's entries. */
    @FunctionalInterface
    interface Lister {
        List<Path> list(Path dir) throws IOException;
    }

    @Autowired
    public WorkspaceReviewFiles(SkepticProperties skeptic) {
        this(skeptic.reviewsDir());
    }

    WorkspaceReviewFiles(Path reviewsDir) {
        this(reviewsDir, WorkspaceReviewFiles::listDirectory);
    }

    WorkspaceReviewFiles(Path reviewsDir, Lister lister) {
        this.reviewsDir = reviewsDir.toAbsolutePath().normalize();
        this.lister = lister;
    }

    private static List<Path> listDirectory(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.toList();
        }
    }

    /** A review file read from disk. */
    public static final class Read {
        private final Path path;
        private final byte[] bytes;

        public Read(Path path, byte[] bytes) {
            this.path = path;
            this.bytes = bytes.clone();
        }

        public Path path() {
            return path;
        }

        public byte[] bytes() {
            return bytes.clone();
        }

        public ParseResult parse() {
            return ReviewFileParser.create().parse(bytes);
        }
    }

    /** The PR's review file, or empty when it has none. Several, a link or an oversized file are a 409. */
    public Optional<Read> find(PrNumber pr) {
        return find(pr, entries());
    }

    /**
     * A reader of review files over one listing of the reviews directory, for a request about many PRs (wave UXa
     * review, UX3-6): each PR's file as {@link #find} reads it, from that listing.
     */
    public Function<PrNumber, Optional<Read>> listing() {
        List<Path> entries = entries();
        return pr -> find(pr, entries);
    }

    private List<Path> entries() {
        if (!Files.isDirectory(reviewsDir)) {
            return List.of();
        }
        try {
            return lister.list(reviewsDir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Optional<Read> find(PrNumber pr, List<Path> entries) {
        List<Path> matches = entries.stream()
                .filter(p -> p.getFileName() != null
                        && isReviewFileName(p.getFileName().toString(), pr))
                .sorted()
                .toList();
        if (matches.isEmpty()) {
            return Optional.empty();
        }
        if (matches.size() > 1) {
            throw ApiProblems.conflict("PR " + pr.value() + " has several review files");
        }
        Path path = matches.getFirst();
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw ApiProblems.conflict("The review file of PR " + pr.value() + " is not a regular file");
            }
            if (Files.size(path) > MAX_BYTES) {
                throw ApiProblems.conflict("The review file of PR " + pr.value() + " is too large");
            }
            return Optional.of(new Read(path, Files.readAllBytes(path)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The Markdown of each finding block in the PR's review file, by file id: the block without its heading line,
     * which the title already carries. Empty when there is no readable review file.
     */
    public Map<String, String> bodies(PrNumber pr) {
        Optional<Read> read;
        try {
            read = find(pr);
        } catch (RuntimeException e) {
            // The findings still list without their text: the review-file endpoint reports the problem
            return Map.of();
        }
        Map<String, String> bodies = new HashMap<>();
        read.flatMap(r -> r.parse().file()).ifPresent(file -> {
            for (Block block : file.blocks()) {
                if (block instanceof FindingBlock finding) {
                    bodies.putIfAbsent(finding.id().toString(), body(finding.rawText()));
                }
            }
        });
        return bodies;
    }

    /** A view of the parsed file, when it parses. */
    public static Optional<ReviewFileView> view(Read read) {
        return read.parse().file().map(file -> file.buildView());
    }

    static String body(String rawText) {
        int newline = rawText.indexOf('\n');
        return newline < 0 ? "" : rawText.substring(newline + 1).strip();
    }

    /** The names the review job promotes: {@code <issue>_pr_<N>_review.md}, compared exactly. */
    static boolean isReviewFileName(String name, PrNumber pr) {
        return name.matches("[A-Za-z0-9][A-Za-z0-9._-]*_pr_" + pr.value() + "_review\\.md");
    }
}
