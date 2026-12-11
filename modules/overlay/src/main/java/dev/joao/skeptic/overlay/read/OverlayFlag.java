package dev.joao.skeptic.overlay.read;

import java.util.Optional;

/**
 * A flag on an overlay entry's contract: what the code does instead, with evidence. Untrusted text.
 *
 * @param symbol the entry's {@code name} as the overlay writes it, which {@code overlay flag} takes
 * @param evidence the evidence the note cites, as a repository {@code file:line}, or empty when it cites none
 * @param location the evidence parsed
 * @param at when the flag was written, as the overlay gives it
 * @param stale the evidence file changed between the module's commit and the viewed commit, or is gone
 */
public record OverlayFlag(
        String symbol,
        String note,
        String evidence,
        Optional<OverlayEvidence> location,
        Optional<String> at,
        boolean stale) {}
