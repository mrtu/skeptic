package dev.joao.skeptic.ai.internal.runner;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The review snapshot of the wave 2b review, AI-4 A4 and A6. */
class ReviewSnapshotsTest {
    @TempDir
    Path temp;

    private Path reviews() throws Exception {
        return Files.createDirectories(temp.resolve("work/review"));
    }

    private Path secret() throws Exception {
        Path secret = temp.resolve("outside/id_ed25519");
        Files.createDirectories(secret.getParent());
        Files.writeString(secret, "PRIVATE KEY");
        return secret;
    }

    @Test
    void aFileSwappedForALinkAfterTheCheckIsRefusedNotFollowed() throws Exception {
        Path from = reviews();
        Path review = from.resolve("NO-ISSUE_pr_1_review.md");
        Files.writeString(review, "# review");
        Path secret = secret();

        // The swap lands exactly between the regular-file check and the open
        ReviewSnapshots.Result result = ReviewSnapshots.take(from, temp.resolve("control/review-snapshot"), file -> {
            if (!file.equals(from)) {
                Files.delete(file);
                Files.createSymbolicLink(file, secret);
            }
        });

        assertThat(result.copies()).isEmpty();
        assertThat(result.skipped()).singleElement().satisfies(s -> {
            assertThat(s.name()).isEqualTo("NO-ISSUE_pr_1_review.md");
            assertThat(s.reason()).contains("without following links");
        });
        try (var copied = Files.list(temp.resolve("control/review-snapshot"))) {
            assertThat(copied).isEmpty();
        }
    }

    @Test
    void regularFilesAreCopiedWithTheirHash() throws Exception {
        Path from = reviews();
        Files.writeString(from.resolve("a.md"), "alpha");
        ReviewSnapshots.Result result =
                ReviewSnapshots.take(from, temp.resolve("snap"), ReviewSnapshots.BeforeOpen.NONE);
        assertThat(result.skipped()).isEmpty();
        assertThat(result.copies()).singleElement().satisfies(c -> {
            assertThat(c.name()).isEqualTo("a.md");
            assertThat(Files.readString(c.copy())).isEqualTo("alpha");
            assertThat(c.sha256()).isEqualTo("8ed3f6ad685b959ead7022518e1af76cd816f8e8ec7ccdda1ed4018e8f2223f8");
        });
    }

    @Test
    void everyEntryThatIsNotCopiedIsReportedWithItsReason() throws Exception {
        Path from = reviews();
        byte[] big = new byte[(int) ReviewSnapshots.MAX_REVIEW_BYTES + 1];
        Files.write(from.resolve("big.md"), big);
        Files.write(from.resolve("limit.md"), new byte[(int) ReviewSnapshots.MAX_REVIEW_BYTES]);
        Files.createSymbolicLink(from.resolve("link.md"), secret());
        Files.createDirectories(from.resolve("dir.md"));
        Path fifo = from.resolve("fifo.md");
        ProcessRunners.jdk()
                .run(ProcessSpec.of("/usr/bin/mkfifo", fifo.toString()).build());

        ReviewSnapshots.Result result =
                ReviewSnapshots.take(from, temp.resolve("snap"), ReviewSnapshots.BeforeOpen.NONE);

        assertThat(result.copies()).extracting(RunOutcome.ReviewSnapshot::name).containsExactly("limit.md");
        assertThat(result.skipped())
                .extracting(RunOutcome.SkippedReview::name)
                .containsExactly("big.md", "dir.md", "fifo.md", "link.md");
        assertThat(reason(result, "big.md")).contains("too large");
        assertThat(reason(result, "link.md")).contains("symbolic link");
        assertThat(reason(result, "dir.md")).contains("directory");
        assertThat(reason(result, "fifo.md")).contains("not a regular file");
        assertThat(new String(Files.readAllBytes(temp.resolve("snap/limit.md")), StandardCharsets.UTF_8))
                .hasSize((int) ReviewSnapshots.MAX_REVIEW_BYTES);
    }

    // --- wave 3 F4-5: a swapped directory, not only a swapped file ---

    /** A directory outside the run holding a file with a review's name. */
    private Path elsewhere(String dir) throws Exception {
        Path elsewhere = Files.createDirectories(temp.resolve(dir));
        Files.writeString(elsewhere.resolve("NO-ISSUE_pr_1_stolen.md"), "PRIVATE KEY");
        return elsewhere;
    }

    @Test
    void aReviewDirectorySwappedForALinkAfterTheCheckIsNotFollowed() throws Exception {
        Path from = reviews();
        Files.writeString(from.resolve("NO-ISSUE_pr_1_review.md"), "# review");
        Path elsewhere = elsewhere("outside/review");

        // A survivor swaps work/review for a link just before it is opened
        ReviewSnapshots.Result result = ReviewSnapshots.take(from, temp.resolve("control/review-snapshot"), path -> {
            if (path.equals(from)) {
                Files.move(from, temp.resolve("work/review-moved"));
                Files.createSymbolicLink(from, elsewhere);
            }
        });

        assertThat(result.copies()).isEmpty();
        assertThat(result.skipped()).singleElement().satisfies(s -> {
            assertThat(s.name()).isEqualTo("*");
            assertThat(s.reason()).contains("not followed");
        });
        assertThat(temp.resolve("control/review-snapshot/NO-ISSUE_pr_1_stolen.md"))
                .doesNotExist();
    }

    @Test
    void aWorkDirectorySwappedForALinkAfterTheCheckIsNotFollowed() throws Exception {
        Path from = reviews();
        Files.writeString(from.resolve("NO-ISSUE_pr_1_review.md"), "# review");
        Path elsewhere = elsewhere("outside/work/review").getParent();

        ReviewSnapshots.Result result = ReviewSnapshots.take(from, temp.resolve("control/review-snapshot"), path -> {
            if (path.equals(from)) {
                Files.move(temp.resolve("work"), temp.resolve("work-moved"));
                Files.createSymbolicLink(temp.resolve("work"), elsewhere);
            }
        });

        assertThat(result.copies()).isEmpty();
        assertThat(result.skipped()).singleElement().satisfies(s -> {
            assertThat(s.name()).isEqualTo("*");
            assertThat(s.reason()).contains("not followed");
        });
        assertThat(temp.resolve("control/review-snapshot/NO-ISSUE_pr_1_stolen.md"))
                .doesNotExist();
    }

    @Test
    void aReviewDirectoryThatIsALinkFromTheStartIsReportedNotFollowed() throws Exception {
        Files.createDirectories(temp.resolve("work"));
        Path elsewhere = elsewhere("outside/review");
        Path from = Files.createSymbolicLink(temp.resolve("work/review"), elsewhere);

        ReviewSnapshots.Result result =
                ReviewSnapshots.take(from, temp.resolve("snap"), ReviewSnapshots.BeforeOpen.NONE);

        assertThat(result.copies()).isEmpty();
        assertThat(result.skipped())
                .singleElement()
                .satisfies(s -> assertThat(s.name()).isEqualTo("*"));
    }

    @Test
    void noReviewDirectoryMeansNothingToReport() throws Exception {
        ReviewSnapshots.Result result =
                ReviewSnapshots.take(temp.resolve("missing"), temp.resolve("snap"), ReviewSnapshots.BeforeOpen.NONE);
        assertThat(result.copies()).isEmpty();
        assertThat(result.skipped()).isEmpty();
    }

    private static String reason(ReviewSnapshots.Result result, String name) {
        Optional<RunOutcome.SkippedReview> found =
                result.skipped().stream().filter(s -> s.name().equals(name)).findFirst();
        return found.orElseThrow().reason();
    }
}
