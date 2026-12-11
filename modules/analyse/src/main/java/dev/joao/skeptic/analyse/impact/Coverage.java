package dev.joao.skeptic.analyse.impact;

/**
 * How complete one impact answer is. Only {@link #COMPLETE} lets an empty list mean "none": every other value says why
 * the list may be missing items.
 */
public enum Coverage {
    /** The search finished: the list is the whole answer. */
    COMPLETE,
    /** The search stopped at a limit (results, symbols visited or time), so more may exist than are listed. */
    TRUNCATED,
    /** The index of the side searched is not ready (not indexed, indexing or failed), so nothing was searched. */
    INDEX_NOT_READY,
    /** The index records nothing the search needs, such as tests when it holds no test entry points. */
    NOT_RECORDED,
    /** The symbol was past the most the impact stage searches ({@link ImpactAnalyser#maxSymbols()}). */
    NOT_SEARCHED;

    /** True when an empty answer means "none". */
    public boolean complete() {
        return this == COMPLETE;
    }

    /** The less complete of two, in the order above, for a unit whose members answered differently. */
    public Coverage worst(Coverage other) {
        return other.rank() > rank() ? other : this;
    }

    private int rank() {
        return switch (this) {
            case COMPLETE -> 0;
            case TRUNCATED -> 1;
            case INDEX_NOT_READY -> 2;
            case NOT_RECORDED -> 3;
            case NOT_SEARCHED -> 4;
        };
    }
}
