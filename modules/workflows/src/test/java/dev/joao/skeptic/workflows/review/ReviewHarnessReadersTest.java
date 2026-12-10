package dev.joao.skeptic.workflows.review;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.workflows.export.HarnessReadersTest;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Wave M3b review, N20-7: closing the review harness closes its git readers, as the export harness does. */
class ReviewHarnessReadersTest {
    @TempDir
    Path temp;

    @Test
    void aReviewHarnessLeavesNoGitReaderBehind() throws Exception {
        Set<Long> before = HarnessReadersTest.catFiles();
        ReviewHarness h = new ReviewHarness(temp);
        h.git.blob(ReviewHarness.HEAD, RepoPath.of("scripts/build.sh"));
        h.diffs.diff(ReviewHarness.MERGE_BASE, ReviewHarness.HEAD);
        assertThat(HarnessReadersTest.catFiles())
                .as("the harness reads through cat-file")
                .isNotEqualTo(before);

        h.close();

        HarnessReadersTest.assertNoneLeft(before);
    }
}
