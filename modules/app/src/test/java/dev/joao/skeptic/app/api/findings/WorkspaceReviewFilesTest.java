package dev.joao.skeptic.app.api.findings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.model.PrNumber;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.ErrorResponseException;

/** Finding the PR's review file as the review job does, and the finding bodies in it. */
class WorkspaceReviewFilesTest {

    @TempDir
    Path dir;

    @Test
    void namesAreComparedExactly() {
        PrNumber pr = PrNumber.of(17);
        assertThat(WorkspaceReviewFiles.isReviewFileName("ENG-12_pr_17_review.md", pr))
                .isTrue();
        assertThat(WorkspaceReviewFiles.isReviewFileName("NO-ISSUE_pr_17_review.md", pr))
                .isTrue();
        assertThat(WorkspaceReviewFiles.isReviewFileName("ENG-12_pr_170_review.md", pr))
                .isFalse();
        assertThat(WorkspaceReviewFiles.isReviewFileName("ENG-12_pr_17_review.md.bak", pr))
                .isFalse();
        assertThat(WorkspaceReviewFiles.isReviewFileName("_pr_17_review.md", pr))
                .isFalse();
        assertThat(WorkspaceReviewFiles.isReviewFileName("../x_pr_17_review.md", pr))
                .isFalse();
    }

    @Test
    void bodiesAreTheBlocksWithoutTheirHeading() {
        WorkspaceFixture.writeReviewFile(dir, 18, WorkspaceFixture.reviewFile(18, "Summary", "W1", "W2"));

        var bodies = new WorkspaceReviewFiles(dir).bodies(PrNumber.of(18));

        assertThat(bodies).containsOnlyKeys("18-W1", "18-W2");
        assertThat(bodies.get("18-W2"))
                .startsWith("- **Where:**")
                .endsWith("- **Rule:** Rule")
                .doesNotContain("18-W2 - Finding");
        assertThat(WorkspaceReviewFiles.body("##### 1-W1 - Only a heading")).isEmpty();
    }

    @Test
    void anOversizedFileIsRefusedAndBodiesStayEmpty() throws IOException {
        Path file = dir.resolve("NO-ISSUE_pr_19_review.md");
        try (RandomAccessFile big = new RandomAccessFile(file.toFile(), "rw")) {
            big.setLength(WorkspaceReviewFiles.MAX_BYTES + 1);
        }
        WorkspaceReviewFiles files = new WorkspaceReviewFiles(dir);

        assertThatThrownBy(() -> files.find(PrNumber.of(19))).isInstanceOf(ErrorResponseException.class);
        assertThat(files.bodies(PrNumber.of(19))).isEmpty();
        assertThat(new WorkspaceReviewFiles(dir.resolve("none")).find(PrNumber.of(19)))
                .isEmpty();
        assertThat(Files.size(file)).isGreaterThan(WorkspaceReviewFiles.MAX_BYTES);
    }
}
