package dev.joao.skeptic.findings.anchors;

import dev.joao.skeptic.core.model.LineRange;
import java.util.List;
import java.util.Optional;

/**
 * What one {@code Where} location became.
 *
 * @param location the location as written
 * @param resolution the file it names, among the changed files at the commit the {@code Where} was written for
 * @param lines one entry per range written, in order. Empty when the path did not resolve or names a whole file
 */
public record LocationResult(WhereLocation location, PathResolution resolution, List<Placed> lines) {
    public LocationResult {
        lines = List.copyOf(lines);
    }

    /** The path resolved, but the location names no lines, so there is nothing to anchor. */
    public boolean wholeFile() {
        return resolution instanceof PathResolution.Resolved && !location.hasLines();
    }

    /**
     * One written range and where it ended up.
     *
     * @param written the range as written
     * @param placement what happened to it
     * @param anchor the anchor at the current heads. Present for {@code AT_HEAD}, {@code MAPPED} and {@code MOVED}
     */
    public record Placed(LineRange written, Placement placement, Optional<DerivedAnchor> anchor) {
        public Placed {
            boolean anchored =
                    placement == Placement.AT_HEAD || placement == Placement.MAPPED || placement == Placement.MOVED;
            if (anchored != anchor.isPresent()) {
                throw new IllegalArgumentException("anchor presence does not match " + placement);
            }
        }
    }

    /** What happened to one written range. */
    public enum Placement {
        /** Written for the current head and anchored there. */
        AT_HEAD,
        /** Written for an older head and found at the same lines at the current head. */
        MAPPED,
        /** Written for an older head and found at other lines, or under a renamed path, at the current head. */
        MOVED,
        /**
         * Written for an older head, and a line changed or was removed since. Also every range of a {@code Where}
         * whose head is not in the clone ({@link WhereAnchors.Basis#ENTRY_NOT_FOUND}), or of a file git could not
         * read: what is at those lines now would be a guess.
         */
        LOST,
        /**
         * The range runs past the end of the file at the commit it was written for, or the file has no text there
         * (a submodule entry).
         */
        PAST_END
    }
}
