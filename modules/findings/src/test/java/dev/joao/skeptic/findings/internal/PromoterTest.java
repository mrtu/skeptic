package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.findings.Promoter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for atomic file promotion with conflict detection. */
class PromoterTest {
    private final Promoter promoter = new PromoterImpl();

    @TempDir
    Path tempDir;

    private Path targetPath;

    @BeforeEach
    void setUp() {
        targetPath = tempDir.resolve("review.md");
    }

    @Test
    void absentAndStillAbsent_writesFile() throws IOException {
        byte[] staged = "# Review\nNew content".getBytes();

        Promoter.PromotionResult result = promoter.promote(staged, targetPath, Optional.empty());

        assertThat(result).isInstanceOf(Promoter.PromotionResult.Success.class);
        assertThat(Files.readAllBytes(targetPath)).isEqualTo(staged);
    }

    @Test
    void unchanged_overwritesWithSameContent() throws IOException {
        byte[] previous = "# Review\nOld content".getBytes();
        Files.write(targetPath, previous);

        byte[] staged = "# Review\nNew content".getBytes();

        Promoter.PromotionResult result = promoter.promote(staged, targetPath, Optional.of(previous));

        assertThat(result).isInstanceOf(Promoter.PromotionResult.Success.class);
        assertThat(Files.readAllBytes(targetPath)).isEqualTo(staged);
    }

    @Test
    void changedDuringJob_nothingWritten_returnsConflict() throws IOException {
        byte[] previous = "# Review\nOld content".getBytes();
        byte[] changedCurrent = "# Review\nSomeone else changed this".getBytes();
        Files.write(targetPath, changedCurrent);

        byte[] staged = "# Review\nNew content from job".getBytes();

        Promoter.PromotionResult result = promoter.promote(staged, targetPath, Optional.of(previous));

        assertThat(result).isInstanceOf(Promoter.PromotionResult.Conflict.class);
        Promoter.PromotionResult.Conflict conflict = (Promoter.PromotionResult.Conflict) result;
        assertThat(conflict.threeWayDiff()).contains("PREVIOUS", "CURRENT", "STAGED");
        assertThat(conflict.threeWayDiff()).contains("Old content");
        assertThat(conflict.threeWayDiff()).contains("Someone else changed this");
        assertThat(conflict.threeWayDiff()).contains("New content from job");

        // Target should still have the changed content
        assertThat(Files.readAllBytes(targetPath)).isEqualTo(changedCurrent);
    }

    @Test
    void targetAppearedDuringJob_returnsConflict() throws IOException {
        byte[] appearedContent = "# Review\nSomeone created this".getBytes();
        Files.write(targetPath, appearedContent);

        byte[] staged = "# Review\nNew content".getBytes();

        Promoter.PromotionResult result = promoter.promote(staged, targetPath, Optional.empty());

        assertThat(result).isInstanceOf(Promoter.PromotionResult.Conflict.class);
        Promoter.PromotionResult.Conflict conflict = (Promoter.PromotionResult.Conflict) result;
        assertThat(conflict.threeWayDiff()).contains("file was absent");
        assertThat(conflict.threeWayDiff()).contains("Someone created this");

        // Target should still have the appeared content
        assertThat(Files.readAllBytes(targetPath)).isEqualTo(appearedContent);
    }

    @Test
    void targetIsSymlink_refuses() throws IOException {
        Path realFile = tempDir.resolve("real.md");
        Files.write(realFile, "real content".getBytes());
        Files.createSymbolicLink(targetPath, realFile);

        byte[] staged = "# Review\nNew content".getBytes();

        assertThatThrownBy(() -> promoter.promote(staged, targetPath, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("symlink");

        // Real file should not be modified
        assertThat(Files.readAllBytes(realFile)).isEqualTo("real content".getBytes());
    }

    @Test
    void tempFileCleanedUpAfterFailedMove() throws IOException {
        // Create a scenario where the move might fail by making the directory read-only after temp creation
        // This is tricky to test portably, so we'll test the cleanup path indirectly

        byte[] staged = "# Review\nNew content".getBytes();
        byte[] previous = "# Review\nOld".getBytes();

        // Write different content to target to cause a conflict
        Files.write(targetPath, "# Review\nChanged".getBytes());

        // This will fail to promote due to conflict
        promoter.promote(staged, targetPath, Optional.of(previous));

        // Check that no temp files are left behind
        assertThat(Files.list(tempDir))
                .filteredOn(p -> p.getFileName().toString().startsWith(".skeptic-promote-"))
                .isEmpty();
    }

    @Test
    void createsParentDirectories() throws IOException {
        Path nestedTarget = tempDir.resolve("subdir1/subdir2/review.md");

        byte[] staged = "# Review\nNew content".getBytes();

        Promoter.PromotionResult result = promoter.promote(staged, nestedTarget, Optional.empty());

        assertThat(result).isInstanceOf(Promoter.PromotionResult.Success.class);
        assertThat(Files.readAllBytes(nestedTarget)).isEqualTo(staged);
    }

    @Test
    void targetDisappearedDuringJob_returnsConflict() throws IOException {
        byte[] previous = "# Review\nOld content".getBytes();
        // Target doesn't exist now

        byte[] staged = "# Review\nNew content".getBytes();

        Promoter.PromotionResult result = promoter.promote(staged, targetPath, Optional.of(previous));

        assertThat(result).isInstanceOf(Promoter.PromotionResult.Conflict.class);
        Promoter.PromotionResult.Conflict conflict = (Promoter.PromotionResult.Conflict) result;
        assertThat(conflict.threeWayDiff()).contains("file is absent");
        assertThat(conflict.threeWayDiff()).contains("Old content");
    }
}
