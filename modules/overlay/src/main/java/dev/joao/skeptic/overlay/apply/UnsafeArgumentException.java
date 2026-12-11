package dev.joao.skeptic.overlay.apply;

/**
 * A value refused as a command argument before any process starts: blank, starting with {@code -}, or holding a line
 * break, a NUL, a control or an invisible format character.
 */
public final class UnsafeArgumentException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    public UnsafeArgumentException(String message) {
        super(message);
    }
}
