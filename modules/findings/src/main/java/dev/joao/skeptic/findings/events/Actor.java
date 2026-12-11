package dev.joao.skeptic.findings.events;

import dev.joao.skeptic.core.job.JobId;
import java.util.Optional;

/**
 * Who made a change to a finding (OpenAPI {@code Actor}).
 *
 * @param id the user's name for {@link Kind#USER}, the job id for a job, empty for {@link Kind#SYSTEM} and {@link
 *     Kind#UNATTRIBUTED}
 */
public record Actor(Kind kind, Optional<String> id) {

    /** OpenAPI {@code ActorKind}. */
    public enum Kind {
        USER,
        ASK_JOB,
        REVIEW_JOB,
        EXPORT_JOB,
        CARRY_JOB,
        /** Skeptic itself, for a change whose caller named no actor. */
        SYSTEM,
        /** A change made outside any recorded operation: kept, shown with a warning, never expected. */
        UNATTRIBUTED;

        boolean isJob() {
            return this == ASK_JOB || this == REVIEW_JOB || this == EXPORT_JOB || this == CARRY_JOB;
        }
    }

    public Actor {
        if (kind == Kind.USER && id.map(String::isBlank).orElse(true)) {
            throw new IllegalArgumentException("a user actor needs a name");
        }
        if (kind.isJob() && id.isEmpty()) {
            throw new IllegalArgumentException("a job actor needs the job: " + kind);
        }
        if ((kind == Kind.SYSTEM || kind == Kind.UNATTRIBUTED) && id.isPresent()) {
            throw new IllegalArgumentException(kind + " has no id");
        }
    }

    public static Actor user(String name) {
        return new Actor(Kind.USER, Optional.of(name.strip()));
    }

    public static Actor reviewJob(JobId job) {
        return new Actor(Kind.REVIEW_JOB, Optional.of(job.value()));
    }

    public static Actor askJob(JobId job) {
        return new Actor(Kind.ASK_JOB, Optional.of(job.value()));
    }

    public static Actor exportJob(JobId job) {
        return new Actor(Kind.EXPORT_JOB, Optional.of(job.value()));
    }

    public static Actor carryJob(JobId job) {
        return new Actor(Kind.CARRY_JOB, Optional.of(job.value()));
    }

    public static Actor system() {
        return new Actor(Kind.SYSTEM, Optional.empty());
    }

    public static Actor unattributed() {
        return new Actor(Kind.UNATTRIBUTED, Optional.empty());
    }
}
