package dev.joao.skeptic.core.facts;

/**
 * Categories of deterministic facts, covering every tier-1 to tier-4 item in DESIGN §6.7.
 *
 * <ul>
 *   <li>Tier 1 (Phase 1): {@code SIZE}, {@code FILE_CLASS}, {@code CI_CHECK}, {@code THREADS},
 *       {@code STACK}, {@code DEPENDENCY_CHANGE}, {@code MIGRATION}, {@code CONFIG_KEY},
 *       {@code SCHEMA_CHANGE}, {@code TEXT_SIGNAL}, {@code PRIOR_FINDINGS}, {@code PENDING_DECISION}
 *   <li>Tier 2 (Phase 2): {@code REMAPPED_FINDING}
 *   <li>Tier 3 (Phase 3): {@code NEW_COMPILE_ERROR}, {@code CHANGED_SYMBOL}, {@code TEST_REACH},
 *       {@code UNTESTED_SYMBOL}
 *   <li>Tier 4 (Phase 4): {@code CHANGE_KIND}, {@code ENTRY_POINT_REACHED}, {@code GRAPH_DIFF},
 *       {@code RISK}
 *   <li>Opt-in (any phase): {@code BAZEL_RESULT}
 * </ul>
 */
public enum FactKind {
    SIZE,
    FILE_CLASS,
    CI_CHECK,
    THREADS,
    STACK,
    DEPENDENCY_CHANGE,
    MIGRATION,
    CONFIG_KEY,
    SCHEMA_CHANGE,
    TEXT_SIGNAL,
    PRIOR_FINDINGS,
    PENDING_DECISION,
    REMAPPED_FINDING,
    NEW_COMPILE_ERROR,
    CHANGED_SYMBOL,
    TEST_REACH,
    UNTESTED_SYMBOL,
    CHANGE_KIND,
    ENTRY_POINT_REACHED,
    GRAPH_DIFF,
    RISK,
    BAZEL_RESULT
}
