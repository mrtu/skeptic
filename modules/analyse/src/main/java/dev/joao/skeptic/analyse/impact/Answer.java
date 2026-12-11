package dev.joao.skeptic.analyse.impact;

import java.util.List;

/**
 * One impact answer: what was found, and how complete it is.
 *
 * @param items what the search found, in the order the index gave
 * @param coverage whether {@code items} is the whole answer
 */
public record Answer<T>(List<T> items, Coverage coverage) {
    public Answer {
        items = List.copyOf(items);
        if (!items.isEmpty() && (coverage == Coverage.INDEX_NOT_READY || coverage == Coverage.NOT_SEARCHED)) {
            throw new IllegalArgumentException("an answer that was not searched has no items: " + coverage);
        }
    }

    /** An answer that was not searched, for the given reason. */
    public static <T> Answer<T> none(Coverage why) {
        return new Answer<>(List.of(), why);
    }
}
