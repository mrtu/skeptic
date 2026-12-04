package dev.joao.skeptic.findings;

import java.nio.file.Path;
import java.util.Optional;

/**
 * Promotes a staged review file to its target path atomically, with conflict detection (DESIGN §7.7
 * step 6). The caller must hold the per-PR lock.
 */
public interface Promoter {
    /**
     * Promote the staged file to the target path if the target's current bytes match the previous
     * bytes (or is still absent).
     *
     * @param staged the staged review file content
     * @param target the target path where the file should be written
     * @param previousBytes the bytes the target had when the job started (empty if it was absent)
     * @return success or conflict with a three-way diff
     */
    PromotionResult promote(byte[] staged, Path target, Optional<byte[]> previousBytes);

    sealed interface PromotionResult {
        record Success() implements PromotionResult {}

        record Conflict(String threeWayDiff) implements PromotionResult {}
    }
}
