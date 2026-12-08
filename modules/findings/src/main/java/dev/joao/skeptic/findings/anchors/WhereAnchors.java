package dev.joao.skeptic.findings.anchors;

import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.CommitSha;
import java.util.List;
import java.util.Optional;

/**
 * The anchors of a finding that is only in the review file, derived from its {@code Where} (DESIGN §7.7, "In file
 * only").
 *
 * @param basis which head the {@code Where} was read against
 * @param writtenAt the head the {@code Where} line numbers refer to: the current head, or the head of the log entry
 *     where the finding's block last changed
 * @param locations one result per location written, in order
 */
public record WhereAnchors(Basis basis, CommitSha writtenAt, List<LocationResult> locations) {
    public WhereAnchors {
        locations = List.copyOf(locations);
    }

    /**
     * The anchors at the current heads, in {@code Where} order. The first is {@link
     * dev.joao.skeptic.core.model.AnchorRole#PRIMARY}, the rest {@code RELATED}. Every one is derived.
     */
    public List<DerivedAnchor> anchors() {
        return locations.stream()
                .flatMap(l -> l.lines().stream())
                .map(LocationResult.Placed::anchor)
                .flatMap(Optional::stream)
                .toList();
    }

    /** The core anchors of {@link #anchors()}. */
    public List<Anchor> coreAnchors() {
        return anchors().stream().map(DerivedAnchor::anchor).toList();
    }

    /** Names that matched several changed files, for the UI to report rather than guess. */
    public List<LocationResult> ambiguous() {
        return locations.stream()
                .filter(l -> l.resolution() instanceof PathResolution.Ambiguous)
                .toList();
    }

    /** Which head the {@code Where} was read against. */
    public enum Basis {
        /** The finding was written (or last changed) at the current head. */
        CURRENT_HEAD,
        /** Carried forward: read at an older log entry's head, then remapped to the current head. */
        LOG_ENTRY,
        /**
         * The log entry's head is not in the clone, shares no history with the merge-base, or its diff could not be
         * read. Paths are resolved at the current head, and every range is {@code LOST}, as its line numbers refer
         * to a head that cannot be checked.
         */
        ENTRY_NOT_FOUND
    }
}
