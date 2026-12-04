package dev.joao.skeptic.core.model;

import java.util.Arrays;
import java.util.Optional;

/** The five re-review dispositions of the {@code /code-review} skill, with the label the review log uses. */
public enum Disposition {
    OPEN("Open"),
    FIXED("Fixed"),
    NOT_RELEVANT("Not relevant"),
    VOIDED("Voided"),
    REGRESSED("Regressed");

    private final String label;

    Disposition(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Matches the review log label, ignoring case and surrounding whitespace. */
    public static Optional<Disposition> fromLabel(String text) {
        String t = text.strip();
        return Arrays.stream(values()).filter(d -> d.label.equalsIgnoreCase(t)).findFirst();
    }

    /** Whether a finding with this disposition stays in the Findings section. */
    public boolean keepsFindingOpen() {
        return this == OPEN || this == REGRESSED;
    }
}
