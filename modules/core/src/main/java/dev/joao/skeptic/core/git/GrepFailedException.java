package dev.joao.skeptic.core.git;

/**
 * {@link GitObjects#grep} could not search, as opposed to searching and finding nothing (wave 3 review, F1-3 and
 * F3-1). {@code git grep} exits 1 for no match and above 1 for every error, so only exit 1 is an empty list.
 *
 * <p>{@link #detail()} is the engine's own short reason, such as {@code trailing backslash (\)}, for
 * {@link Reason#INVALID_PATTERN} and {@link Reason#INVALID_GLOB}. It names nothing outside the caller's own
 * arguments. For {@link Reason#FAILED} it is empty, and the message, which may name the repository, is for logs.
 */
public final class GrepFailedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** Why the search failed. */
    public enum Reason {
        /** The pattern is not an extended regular expression the engine accepts. */
        INVALID_PATTERN,
        /** The path glob is not a pathspec git accepts, such as unknown {@code :(magic)}. */
        INVALID_GLOB,
        /** Anything else: an unknown commit, a corrupt object, a git that could not run. */
        FAILED
    }

    private final Reason reason;
    private final String detail;

    public GrepFailedException(Reason reason, String detail, String message) {
        super(message);
        this.reason = reason;
        this.detail = detail;
    }

    public Reason reason() {
        return reason;
    }

    /** The engine's reason for a bad pattern or glob, safe to show the caller. Empty for {@link Reason#FAILED}. */
    public String detail() {
        return detail;
    }
}
