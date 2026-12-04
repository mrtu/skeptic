package dev.joao.skeptic.core;

/**
 * A fault outside Skeptic's control: a process that could not start, an unreadable repository, a broken
 * database. Expected failures, such as a lint error or a rejected submission, are result types instead.
 */
public class InfrastructureException extends RuntimeException {
    public InfrastructureException(String message) {
        super(message);
    }

    public InfrastructureException(String message, Throwable cause) {
        super(message, cause);
    }
}
