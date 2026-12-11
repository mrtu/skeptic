package dev.joao.skeptic.findings.events;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.findings.edits.EditId;
import java.util.Optional;

/**
 * What an event points at (OpenAPI {@code FindingEvent.refs}).
 *
 * @param edit the pending edit the event made, closed or exported
 * @param message the thread message (THR-2)
 * @param job the job that made the change
 * @param logEntry the review log entry the change came with, as the file names it. Untrusted
 * @param rollbackOf for {@link EventOperation#ROLLBACK_REQUESTED}, the event the finding was reverted to
 */
public record EventRefs(
        Optional<EditId> edit,
        Optional<String> message,
        Optional<JobId> job,
        Optional<String> logEntry,
        Optional<String> rollbackOf) {

    public static EventRefs none() {
        return new EventRefs(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }

    public static EventRefs job(JobId job) {
        return none().withJob(job);
    }

    public static EventRefs edit(EditId edit) {
        return none().withEdit(edit);
    }

    public EventRefs withEdit(EditId e) {
        return new EventRefs(Optional.of(e), message, job, logEntry, rollbackOf);
    }

    public EventRefs withJob(JobId j) {
        return new EventRefs(edit, message, Optional.of(j), logEntry, rollbackOf);
    }

    public EventRefs withLogEntry(String entry) {
        return new EventRefs(edit, message, job, Optional.of(entry), rollbackOf);
    }

    public EventRefs withMessage(String m) {
        return new EventRefs(edit, Optional.of(m), job, logEntry, rollbackOf);
    }

    public EventRefs withRollbackOf(String event) {
        return new EventRefs(edit, message, job, logEntry, Optional.of(event));
    }

    /** These refs with each one {@code other} has in their place. */
    public EventRefs over(EventRefs other) {
        return new EventRefs(
                other.edit.or(() -> edit),
                other.message.or(() -> message),
                other.job.or(() -> job),
                other.logEntry.or(() -> logEntry),
                other.rollbackOf.or(() -> rollbackOf));
    }
}
