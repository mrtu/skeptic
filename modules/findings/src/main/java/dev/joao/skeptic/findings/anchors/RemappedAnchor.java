package dev.joao.skeptic.findings.anchors;

import dev.joao.skeptic.core.model.Anchor;
import java.util.Optional;

/**
 * An anchor carried to new heads.
 *
 * @param before the anchor as it was
 * @param status mapped, moved or lost
 * @param after the anchor at the target commit, derived, with the same role. Empty exactly when {@code LOST}
 */
public record RemappedAnchor(Anchor before, AnchorStatus status, Optional<DerivedAnchor> after) {
    public RemappedAnchor {
        if ((status == AnchorStatus.LOST) == after.isPresent()) {
            throw new IllegalArgumentException("a lost anchor has no target, any other has one: " + status);
        }
    }
}
