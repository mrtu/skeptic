package dev.joao.skeptic.findings.anchors;

/**
 * Why an anchor was {@link AnchorStatus#LOST} (wave UXb review, F24-3): "since the last review" tells a changed line
 * from one git could not map by this, not by a diff of its own.
 */
public enum LostBecause {
    /**
     * The mapping ran: the lines were changed or removed, the file was deleted, or the text at the mapped lines is not
     * the anchor's.
     */
    NOT_FOUND,
    /**
     * Git could not map or read it: the anchor's commit or file is not in the clone, the diff timed out or is over its
     * cap, or the file at the target could not be read.
     */
    UNMAPPABLE
}
