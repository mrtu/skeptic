package dev.joao.skeptic.core.model;

import dev.joao.skeptic.core.id.Ulid;

/** Skeptic's surrogate key for a finding. Stable from creation, unlike the file id which is assigned later. */
public record FindingKey(String value) {
    public FindingKey {
        Checks.require(Ulid.isValid(value), "not a ULID: " + value);
    }

    public static FindingKey of(String value) {
        return new FindingKey(value);
    }

    @Override
    public String toString() {
        return value;
    }
}
