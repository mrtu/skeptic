package dev.joao.skeptic.core.pr;

import java.time.Instant;

/**
 * A comment in a review thread.
 *
 * @param author comment author
 * @param body comment body
 * @param createdAt when the comment was created
 */
public record ThreadComment(String author, String body, Instant createdAt) {}
