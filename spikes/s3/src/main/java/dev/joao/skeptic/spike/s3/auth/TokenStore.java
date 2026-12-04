package dev.joao.skeptic.spike.s3.auth;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory store mapping bearer tokens to job contexts.
 * In production this would be a secure token service with expiry.
 */
@Component
public class TokenStore {

    private final Map<String, JobContext> tokens = new ConcurrentHashMap<>();

    /**
     * Register a new token for a job.
     */
    public void register(String token, JobContext context) {
        tokens.put(token, context);
    }

    /**
     * Look up the job context for a token.
     */
    public Optional<JobContext> lookup(String token) {
        return Optional.ofNullable(tokens.get(token));
    }

    /**
     * Revoke a token - subsequent requests with this token will be refused.
     */
    public void revoke(String token) {
        tokens.remove(token);
    }

    /**
     * Check if a token is valid (not revoked).
     */
    public boolean isValid(String token) {
        return tokens.containsKey(token);
    }
}
