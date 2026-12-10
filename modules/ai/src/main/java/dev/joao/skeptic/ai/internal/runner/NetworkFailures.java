package dev.joao.skeptic.ai.internal.runner;

import java.util.List;
import java.util.Locale;

/**
 * Tells a {@code claude} failure the network caused from the failure's own words (JOB-2): the {@code result} text or
 * the stderr of a call that lost its connection to the API, or could not resolve its host. Nothing outside is polled.
 */
public final class NetworkFailures {
    /**
     * What the API client and Node say when the network is gone: the SDK's {@code APIConnectionError} ("Connection
     * error."), Node's socket and DNS codes, {@code fetch failed}.
     */
    static final List<String> MARKERS = List.of(
            "connection error",
            "econnreset",
            "econnrefused",
            "enotfound",
            "eai_again",
            "etimedout",
            "enetunreach",
            "enetdown",
            "ehostunreach",
            "socket hang up",
            "fetch failed",
            "network error",
            "getaddrinfo",
            "request timed out");

    private NetworkFailures() {}

    /** Whether {@code text} names a lost connection or a failed name lookup. */
    public static boolean matches(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return MARKERS.stream().anyMatch(lower::contains);
    }
}
