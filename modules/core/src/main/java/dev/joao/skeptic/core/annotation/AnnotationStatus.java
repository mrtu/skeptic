package dev.joao.skeptic.core.annotation;

import dev.joao.skeptic.core.model.Checks;
import java.util.Locale;

/**
 * An annotation's state in its kind's own words (OPEN, resolved, stale, proposed), and
 * a tone for its colour (§3.1).
 *
 * @param state 1 to {@value #STATE_MAX} printable ASCII characters
 */
public record AnnotationStatus(String state, Tone tone) {

    /** The most characters of a state. */
    public static final int STATE_MAX = 40;

    /** The colour family a status is drawn in. */
    public enum Tone {
        DANGER,
        ATTENTION,
        ACCENT,
        NEUTRAL,
        DONE;

        /** The wire name, lower case. */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public AnnotationStatus {
        Checks.require(
                state.length() <= STATE_MAX && state.matches("[!-~]([ -~]*[!-~])?"),
                "a status state is 1 to " + STATE_MAX + " printable ASCII characters: " + state);
    }

    public static AnnotationStatus of(String state, Tone tone) {
        return new AnnotationStatus(state, tone);
    }
}
