package dev.joao.skeptic.core.job;

import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.model.Checks;

/** A job id, a ULID. */
public record JobId(String value) {
    public JobId {
        Checks.require(Ulid.isValid(value), "not a ULID: " + value);
    }

    public static JobId of(String value) {
        return new JobId(value);
    }

    @Override
    public String toString() {
        return value;
    }
}
