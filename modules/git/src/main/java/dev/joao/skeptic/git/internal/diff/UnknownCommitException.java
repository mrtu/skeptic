package dev.joao.skeptic.git.internal.diff;

/**
 * A commit given to {@link RealDiffSource} is not in the repository, or two commits share no history. It is the
 * one diff failure that means "cannot be mapped" rather than "something broke": parse errors, timeouts and
 * truncated output are other exceptions.
 */
public final class UnknownCommitException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    public UnknownCommitException(String message) {
        super(message);
    }
}
