package dev.joao.skeptic.core.annotation;

import dev.joao.skeptic.core.model.Checks;

/**
 * The native object an annotation stands for, whose own panel holds its actions (§3.3): a finding, a hint, a thread,
 * a plan, an overlay note, a proposal, an explanation, a graph note.
 *
 * @param kind lower case letters and dashes, at most 40 characters
 * @param id the object's id in its own store, 1 to {@value #ID_MAX} printable ASCII characters
 */
public record AnnotationOwner(String kind, String id) {

    /** The most characters of an id. */
    public static final int ID_MAX = 256;

    public AnnotationOwner {
        Checks.require(kind.matches("[a-z][a-z-]{0,39}"), "an owner kind is lower case letters and dashes: " + kind);
        Checks.require(
                id.length() <= ID_MAX && id.matches("[!-~]+"),
                "an owner id is 1 to " + ID_MAX + " printable ASCII characters without spaces");
    }

    public static AnnotationOwner of(String kind, String id) {
        return new AnnotationOwner(kind, id);
    }
}
