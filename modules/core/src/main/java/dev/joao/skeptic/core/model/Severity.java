package dev.joao.skeptic.core.model;

import java.util.Arrays;
import java.util.Optional;

/** Finding severity, in descending order, with the letter used in finding ids such as {@code 18163-W1}. */
public enum Severity {
    BLOCKER('B', "Blockers"),
    WARNING('W', "Warnings"),
    SUGGESTION('S', "Suggestions"),
    NIT('N', "Nits");

    private final char letter;
    private final String heading;

    Severity(char letter, String heading) {
        this.letter = letter;
        this.heading = heading;
    }

    public char letter() {
        return letter;
    }

    /** The plural used in review file headings, e.g. {@code Warnings}. */
    public String heading() {
        return heading;
    }

    public static Optional<Severity> fromLetter(char letter) {
        return Arrays.stream(values()).filter(s -> s.letter == letter).findFirst();
    }
}
