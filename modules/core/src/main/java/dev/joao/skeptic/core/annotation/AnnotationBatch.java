package dev.joao.skeptic.core.annotation;

import dev.joao.skeptic.core.model.Checks;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * One provider's answer (§3.4): its state, why when not {@link State#OK}, and its annotations. The page lists each
 * provider's state in {@code sources}, so a provider that is off, has nothing to read yet, or failed never fails the
 * page.
 *
 * @param detail for people, at most {@value #DETAIL_MAX} code points. Required unless the state is {@link State#OK}
 * @param items only when {@link State#OK}, with unique ids
 */
public record AnnotationBatch(State state, Optional<String> detail, List<Annotation> items) {

    /** The most code points of a detail. */
    public static final int DETAIL_MAX = 300;

    /** A provider's state for one request. */
    public enum State {
        /** Read: the items are all it has for the query. */
        OK,
        /** Turned off in the configuration, the overlay for one. */
        OFF,
        /** Nothing to read at this head yet: no plan, no explanation, no review. */
        NOT_RUN,
        /** Reading failed. The app also sets it when a provider throws. */
        FAILED
    }

    public AnnotationBatch {
        Checks.require(state == State.OK || detail.isPresent(), "a " + state + " batch says why");
        detail.ifPresent(d -> Checks.require(
                !d.isBlank() && d.codePointCount(0, d.length()) <= DETAIL_MAX,
                "a detail is 1 to " + DETAIL_MAX + " code points"));
        Checks.require(state == State.OK || items.isEmpty(), "only an OK batch has items");
        Set<String> ids = new HashSet<>();
        for (Annotation a : items) {
            Checks.require(ids.add(a.id()), "duplicate annotation id " + a.id());
        }
        items = List.copyOf(items);
    }

    public static AnnotationBatch ok(List<Annotation> items) {
        return new AnnotationBatch(State.OK, Optional.empty(), items);
    }

    public static AnnotationBatch empty(State state, String detail) {
        return new AnnotationBatch(state, Optional.of(detail), List.of());
    }
}
