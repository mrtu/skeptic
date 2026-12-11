package dev.joao.skeptic.overlay.internal.apply;

import java.util.Optional;

/**
 * Whether a value may be one argument of an overlay CLI command (DESIGN §14). Proposals carry agent-written text that
 * reaches {@code overlay learn}, {@code flow} and {@code flag} as arguments, so a value that could be taken as an
 * option or split a line is refused before any process starts: empty or blank, a leading {@code -}, a line break, a
 * NUL, any other control character, or an invisible format character (bidi overrides, zero-width characters) and the
 * Unicode line and paragraph separators.
 */
public final class CliArgs {
    private CliArgs() {}

    /** Why the value can't be an argument, or empty when it can. */
    public static Optional<String> problem(String value) {
        if (value.isBlank()) {
            return Optional.of("is blank");
        }
        if (value.startsWith("-")) {
            return Optional.of("starts with '-', which a command would take as an option");
        }
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            if (cp == '\n' || cp == '\r' || cp == 0x2028 || cp == 0x2029) {
                return Optional.of("holds a line break");
            }
            if (cp == 0) {
                return Optional.of("holds a NUL character");
            }
            if (Character.isISOControl(cp)) {
                return Optional.of("holds a control character (U+%04X)".formatted(cp));
            }
            if (Character.getType(cp) == Character.FORMAT) {
                return Optional.of("holds an invisible format character (U+%04X)".formatted(cp));
            }
            i += Character.charCount(cp);
        }
        return Optional.empty();
    }
}
