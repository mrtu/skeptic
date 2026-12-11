package dev.joao.skeptic.core.annotation;

import dev.joao.skeptic.core.model.Checks;
import dev.joao.skeptic.core.model.CodeRef;
import java.util.Optional;

/**
 * A target's ref resolved against the requested head (§2.4, §2.6, §3.4).
 *
 * @param at the ref at the requested head (the merge-base for a BASE ref), symbol refs given their declaration's path
 *     and lines when the index has them. Present unless the state is {@link State#LOST} or {@link State#UNRESOLVED}
 * @param inDiff whether {@code at} is in a file the PR changes on its side, so a click reveals it in the diff. False
 *     without {@code at}
 * @param reason why the ref could not be carried or resolved, for its tooltip: required for {@link State#LOST} and
 *     {@link State#UNRESOLVED}, at most {@value #REASON_MAX} code points
 */
public record ResolvedRef(State state, Optional<CodeRef> at, boolean inDiff, Optional<String> reason) {

    /** The most code points of a reason. */
    public static final int REASON_MAX = 200;

    /** How a ref relates to the requested head. */
    public enum State {
        /** The ref is at the requested head already. */
        CURRENT,
        /** Carried from another commit, at the same lines. */
        UNCHANGED,
        /** Carried from another commit, at other lines. */
        MOVED,
        /** Carried, but the lines are inside a changed hunk. */
        CODE_CHANGED,
        /** Gone at the requested head: the lines, the symbol or the call. */
        LOST,
        /** Could not be resolved: no declaration in the index, or the index is not ready. */
        UNRESOLVED
    }

    public ResolvedRef {
        boolean placed = state != State.LOST && state != State.UNRESOLVED;
        Checks.require(at.isPresent() == placed, "a " + state + " ref " + (placed ? "needs" : "has no") + " `at`");
        Checks.require(!inDiff || at.isPresent(), "only a placed ref can be in the diff");
        Checks.require(placed || reason.isPresent(), "a " + state + " ref needs a reason");
        reason.ifPresent(r -> Checks.require(
                !r.isBlank() && r.codePointCount(0, r.length()) <= REASON_MAX,
                "a reason is 1 to " + REASON_MAX + " code points"));
    }

    /** A ref placed at the requested head. */
    public static ResolvedRef placed(State state, CodeRef at, boolean inDiff) {
        return new ResolvedRef(state, Optional.of(at), inDiff, Optional.empty());
    }

    /** A ref that is {@link State#LOST} or {@link State#UNRESOLVED}. */
    public static ResolvedRef unplaced(State state, String reason) {
        return new ResolvedRef(state, Optional.empty(), false, Optional.of(reason));
    }
}
