package dev.joao.skeptic.app.api.explain;

import java.util.Optional;

/**
 * The pre-flight gate an explanation's runner asks (AI-9), asked by the API first so a refusal stores nothing. Empty
 * when the gate is open, else why not.
 */
@FunctionalInterface
public interface ExplainGate {
    Optional<String> refusal();
}
