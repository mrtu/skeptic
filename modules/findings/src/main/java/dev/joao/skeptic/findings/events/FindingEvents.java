package dev.joao.skeptic.findings.events;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Reads the findings' history (finding-threads §4.3): newest first, paged by event id. Every change to a finding is
 * written in the change's own transaction by the module that made it, so there is nothing to write here.
 *
 * <p>A read first folds any change made outside a recorded operation into an {@link Actor.Kind#UNATTRIBUTED} event, so
 * it needs the writer data source. Implementation: {@code FindingsModule.events}.
 */
public interface FindingEvents {
    /** The most events one page returns. */
    int MAX_LIMIT = 500;

    /**
     * A finding's events, newest first.
     *
     * @param before an event id: only older events. Empty for the newest
     * @param limit at most this many, 1 to {@link #MAX_LIMIT}
     */
    List<FindingEvent> of(FindingKey finding, Optional<String> before, int limit);

    /** The events of every finding of a PR that {@code filter} keeps, newest first. */
    List<FindingEvent> ofPr(PrNumber pr, Optional<String> before, int limit, Filter filter);

    /**
     * Which events a PR's activity shows.
     *
     * @param actors the actor kinds kept, every kind when empty
     * @param operations the operations kept, every operation when empty
     */
    record Filter(Set<Actor.Kind> actors, Set<EventOperation> operations) {
        public Filter {
            actors = Set.copyOf(actors);
            operations = Set.copyOf(operations);
        }

        public static Filter all() {
            return new Filter(Set.of(), Set.of());
        }

        public boolean keeps(FindingEvent e) {
            return (actors.isEmpty() || actors.contains(e.actor().kind()))
                    && (operations.isEmpty() || operations.contains(e.operation()));
        }
    }
}
