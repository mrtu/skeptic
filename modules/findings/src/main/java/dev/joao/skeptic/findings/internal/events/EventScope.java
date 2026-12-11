package dev.joao.skeptic.findings.internal.events;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * One open scope, inside the transaction of the change it attributes (finding-threads §4.1). Opened and closed by
 * {@link EventScopes#within}: the method that changes findings only says, where it knows better than the scope's
 * spec, what it did to one finding.
 */
public final class EventScope {
    private final long id;
    private final EventSpec spec;
    private final Map<FindingKey, Note> notes = new LinkedHashMap<>();

    /** What the method says of one finding, over the scope's spec. */
    record Note(Optional<EventOperation> operation, Optional<String> reason, EventRefs refs) {}

    EventScope(long id, EventSpec spec) {
        this.id = id;
        this.spec = spec;
    }

    long id() {
        return id;
    }

    EventSpec spec() {
        return spec;
    }

    /**
     * The operation, reason and refs of the event of {@code finding}, if the scope changed it. A later note of the same
     * finding replaces an empty part only with a present one.
     */
    public void note(FindingKey finding, Optional<EventOperation> operation, Optional<String> reason, EventRefs refs) {
        Note earlier = notes.get(finding);
        notes.put(
                finding,
                earlier == null
                        ? new Note(operation, reason, refs)
                        : new Note(
                                operation.or(earlier::operation),
                                reason.or(earlier::reason),
                                earlier.refs().over(refs)));
    }

    public void note(FindingKey finding, EventOperation operation, EventRefs refs) {
        note(finding, Optional.of(operation), Optional.empty(), refs);
    }

    Optional<Note> noteOf(FindingKey finding) {
        return Optional.ofNullable(notes.get(finding));
    }
}
