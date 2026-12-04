package dev.joao.skeptic.core.model;

/** Argument checks shared by the value types. */
public final class Checks {
    private Checks() {}

    /** Throws {@link IllegalArgumentException} with {@code message} unless {@code condition} holds. */
    public static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
