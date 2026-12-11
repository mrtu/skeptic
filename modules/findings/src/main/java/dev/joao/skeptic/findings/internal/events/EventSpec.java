package dev.joao.skeptic.findings.internal.events;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import java.util.Optional;

/**
 * What one scope records: who, what operation, why, at which head, with which refs. A finding a scope touched can
 * override the operation, reason and refs with {@link EventScope#note}.
 */
public record EventSpec(
        Actor actor, EventOperation operation, Optional<String> reason, Optional<CommitSha> head, EventRefs refs) {

    public static EventSpec of(Actor actor, EventOperation operation) {
        return new EventSpec(actor, operation, Optional.empty(), Optional.empty(), EventRefs.none());
    }

    public EventSpec reason(String why) {
        return new EventSpec(actor, operation, Optional.of(why), head, refs);
    }

    public EventSpec head(CommitSha at) {
        return new EventSpec(actor, operation, reason, Optional.of(at), refs);
    }

    public EventSpec head(Optional<CommitSha> at) {
        return new EventSpec(actor, operation, reason, at, refs);
    }

    public EventSpec refs(EventRefs r) {
        return new EventSpec(actor, operation, reason, head, r);
    }
}
