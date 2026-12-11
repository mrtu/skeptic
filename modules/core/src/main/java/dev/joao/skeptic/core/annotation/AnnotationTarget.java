package dev.joao.skeptic.core.annotation;

import dev.joao.skeptic.core.model.CodeRef;
import java.util.Optional;

/**
 * Where an annotation sits (§3.1): a ref, what it is to the annotation, and, once the app has resolved it against the
 * requested head (§3.4), where it is there. A provider may leave {@code resolved} empty: the app fills it.
 */
public record AnnotationTarget(CodeRef ref, Role role, Optional<ResolvedRef> resolved) {

    /** What a target is to its annotation. */
    public enum Role {
        /** Where the annotation is: a finding's primary anchor, a note's symbol. */
        PRIMARY,
        /** Supporting evidence elsewhere. */
        RELATED,
        /** A call site. */
        SITE,
        /** One step of a flow. */
        STEP
    }

    /** A target not resolved yet. */
    public static AnnotationTarget of(CodeRef ref, Role role) {
        return new AnnotationTarget(ref, role, Optional.empty());
    }

    /** The same target resolved. */
    public AnnotationTarget withResolved(ResolvedRef resolved) {
        return new AnnotationTarget(ref, role, Optional.of(resolved));
    }
}
