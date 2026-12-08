package dev.joao.skeptic.findings.anchors;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.model.Anchor;

/**
 * An anchor Skeptic placed, with the text of its lines at its commit. {@link Anchor#derived()} is true for anchors
 * read from {@code Where} or moved to another commit. A remap that leaves an agent's anchor at its own commit keeps
 * its flag.
 *
 * @param anchor the anchor, pinned to its commit and side
 * @param quotedText the anchored lines joined with {@code \n}, whose SHA-256 is {@link Anchor#quotedSha256()}
 */
public record DerivedAnchor(Anchor anchor, String quotedText) {

    /** The same anchor as the submission sink and the merger store it: the commit follows from the side. */
    public AnchorInput toInput() {
        return new AnchorInput(anchor.side(), anchor.path(), anchor.lines(), quotedText, anchor.role());
    }
}
