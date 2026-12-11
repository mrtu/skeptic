package dev.joao.skeptic.findings.thread;

import java.util.Optional;

/**
 * Who wrote a thread message (OpenAPI {@code ThreadMessage.author} and {@code by}).
 *
 * @param by the user's name as the app names them, for {@link Kind#USER} only
 */
public record Author(Kind kind, Optional<String> by) {

    /** The three authors of §1. */
    public enum Kind {
        /** The user. */
        USER,
        /** The agent of an {@code ASK} job. */
        AGENT,
        /** Skeptic, in its own words: a failed or cancelled reply, a budget refusal. */
        SYSTEM
    }

    public Author {
        if ((kind == Kind.USER) != by.isPresent()) {
            throw new IllegalArgumentException("a user message, and only one, names its user");
        }
        if (by.isPresent() && by.get().isBlank()) {
            throw new IllegalArgumentException("a user's name is not blank");
        }
    }

    public static Author user(String name) {
        return new Author(Kind.USER, Optional.of(name.strip()));
    }

    public static Author agent() {
        return new Author(Kind.AGENT, Optional.empty());
    }

    public static Author system() {
        return new Author(Kind.SYSTEM, Optional.empty());
    }
}
