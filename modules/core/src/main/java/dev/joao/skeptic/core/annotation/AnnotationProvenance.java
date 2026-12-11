package dev.joao.skeptic.core.annotation;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Checks;
import dev.joao.skeptic.core.model.CommitSha;
import java.time.Instant;
import java.util.Optional;

/**
 * Where an annotation came from (§3.1, §4).
 *
 * @param job the job that wrote it, for agent annotations
 * @param commit the head it was made at
 * @param at when it was made
 * @param by who made it, for display: a GitHub login, the user, a model. At most {@value #BY_MAX} code points, untrusted
 * @param outOfDate why it may no longer hold at the requested head, when it may not
 */
public record AnnotationProvenance(
        Optional<JobId> job, CommitSha commit, Instant at, Optional<String> by, Optional<OutOfDate> outOfDate) {

    /** The most code points of {@code by}. */
    public static final int BY_MAX = 100;

    /** Why an annotation may be out of date. */
    public enum OutOfDate {
        /** The PR has a newer head than the one it was made at. */
        HEAD_CHANGED,
        /** The overlay changed since it was made. */
        OVERLAY_CHANGED
    }

    public AnnotationProvenance {
        by.ifPresent(b -> Checks.require(
                !b.isBlank() && b.codePointCount(0, b.length()) <= BY_MAX, "`by` is 1 to " + BY_MAX + " code points"));
    }

    /** Made at {@code commit} at {@code at}, by nobody named, not out of date. */
    public static AnnotationProvenance at(CommitSha commit, Instant at) {
        return new AnnotationProvenance(Optional.empty(), commit, at, Optional.empty(), Optional.empty());
    }
}
