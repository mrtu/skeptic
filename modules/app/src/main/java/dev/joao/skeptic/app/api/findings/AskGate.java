package dev.joao.skeptic.app.api.findings;

import java.util.Optional;

/**
 * Whether an agent's reply may start now (THR §7): the pre-flight gate the review's runner asks, so a reply is refused
 * with {@code PREFLIGHT_NOT_PASSED} before anything is posted, as the job itself would end. {@code AskWiring} makes it
 * from {@code claude}'s setup.
 */
@FunctionalInterface
public interface AskGate {
    /** Why no reply may start, empty when one may. Skeptic's words, never a model's. */
    Optional<String> refusal();
}
