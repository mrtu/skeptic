package dev.joao.skeptic.findings.edits;

import dev.joao.skeptic.core.id.Ulid;

/** The id of one pending edit, a ULID, so ids sort in the order the edits were made. */
public record EditId(String value) {
    public EditId {
        if (!Ulid.isValid(value)) {
            throw new IllegalArgumentException("not a ULID: " + value);
        }
    }

    public static EditId of(String value) {
        return new EditId(value);
    }

    @Override
    public String toString() {
        return value;
    }
}
