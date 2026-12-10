package dev.joao.skeptic.overlay.read;

import java.util.Optional;

/**
 * A flag on an overlay symbol's contract: what the code does instead, with evidence. Untrusted text.
 *
 * @param symbol the overlay symbol the flag is on, as the overlay writes it
 * @param evidence the evidence as written, usually {@code file:line}
 * @param location the evidence parsed, when it is a valid {@code file:line}
 * @param stale the evidence file changed between the overlay commit and the viewed commit, or is gone
 */
public record OverlayFlag(
        String symbol, String note, String evidence, Optional<OverlayEvidence> location, boolean stale) {}
