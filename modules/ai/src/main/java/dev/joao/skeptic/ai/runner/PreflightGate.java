package dev.joao.skeptic.ai.runner;

import java.util.Optional;

/**
 * Decides whether AI runs may start (DESIGN §7.4: no AI job until the pre-flight canary passes for the
 * installed CLI version and settings template). Implemented by {@code ai.canary.PreflightLedgerGate}.
 */
@FunctionalInterface
public interface PreflightGate {
    /** Why runs are refused, or empty when they may start. */
    Optional<String> refusal();
}
