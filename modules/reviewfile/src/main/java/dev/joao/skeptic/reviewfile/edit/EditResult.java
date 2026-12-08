package dev.joao.skeptic.reviewfile.edit;

import java.util.List;

/**
 * The outcome of an editor operation: the edited value, or the reasons the edit was refused. A refused
 * edit leaves the input unchanged. Reasons cite the {@code review_lint.py} rule they protect where there
 * is one, for example {@code R022}.
 *
 * @param <T> the edited value, usually a {@link dev.joao.skeptic.reviewfile.ReviewFile}
 */
public sealed interface EditResult<T> permits EditResult.Applied, EditResult.Rejected {

    /** The edit was applied. */
    record Applied<T>(T value) implements EditResult<T> {}

    /**
     * The edit was refused.
     *
     * @param reasons one human-readable reason per problem, never empty
     */
    record Rejected<T>(List<String> reasons) implements EditResult<T> {
        public Rejected {
            reasons = List.copyOf(reasons);
            if (reasons.isEmpty()) {
                throw new IllegalArgumentException("a rejected edit needs at least one reason");
            }
        }
    }

    static <T> EditResult<T> applied(T value) {
        return new Applied<>(value);
    }

    static <T> EditResult<T> rejected(List<String> reasons) {
        return new Rejected<>(reasons);
    }

    static <T> EditResult<T> rejected(String reason) {
        return new Rejected<>(List.of(reason));
    }

    /** Whether the edit was applied. */
    default boolean isApplied() {
        return this instanceof Applied;
    }

    /** The reasons for a refusal, empty when the edit was applied. */
    default List<String> reasons() {
        return switch (this) {
            case Applied<T> _ -> List.of();
            case Rejected<T> r -> r.reasons();
        };
    }

    /**
     * The edited value.
     *
     * @throws IllegalStateException with the reasons if the edit was refused
     */
    default T orElseThrow() {
        return switch (this) {
            case Applied<T> a -> a.value();
            case Rejected<T> r -> throw new IllegalStateException("edit refused: " + String.join("; ", r.reasons()));
        };
    }
}
