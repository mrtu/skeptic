package dev.joao.skeptic.spike.s3.auth;

/**
 * Job context extracted from bearer token and made available to tool handlers.
 */
public record JobContext(String jobId, int prNumber) {
}
