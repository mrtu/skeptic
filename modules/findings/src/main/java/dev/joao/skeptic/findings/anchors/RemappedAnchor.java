package dev.joao.skeptic.findings.anchors;

import dev.joao.skeptic.core.model.Anchor;
import java.util.Optional;

/**
 * An anchor carried to new heads.
 *
 * @param before the anchor as it was
 * @param status mapped, moved or lost
 * @param after the anchor at the target commit, derived, with the same role. Empty exactly when {@code LOST}
 * @param lostBecause why a {@code LOST} anchor was lost, as the service says it (wave UXb review, F24-3). Empty for
 *     any other status, and for a lost anchor whose maker did not say
 */
public record RemappedAnchor(
        Anchor before, AnchorStatus status, Optional<DerivedAnchor> after, Optional<LostBecause> lostBecause) {
    public RemappedAnchor {
        if ((status == AnchorStatus.LOST) == after.isPresent()) {
            throw new IllegalArgumentException("a lost anchor has no target, any other has one: " + status);
        }
        if (lostBecause.isPresent() && status != AnchorStatus.LOST) {
            throw new IllegalArgumentException("only a lost anchor says why it was lost: " + status);
        }
    }

    /** An anchor with no reason given for a loss. */
    public RemappedAnchor(Anchor before, AnchorStatus status, Optional<DerivedAnchor> after) {
        this(before, status, after, Optional.empty());
    }

    /** A lost anchor, and why. */
    public static RemappedAnchor lost(Anchor before, LostBecause because) {
        return new RemappedAnchor(before, AnchorStatus.LOST, Optional.empty(), Optional.of(because));
    }
}
