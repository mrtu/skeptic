package dev.joao.skeptic.app.api.findings;

import java.util.Optional;

/**
 * Whether the app takes human edits and exports (W-1). Every export writes a {@code human pass} log entry and lints
 * the result with the user's own {@code review_lint.py}. Before the skill's SKL-2 change the linter refuses that
 * kind, so every export would fail and a pending edit would hold every review of its PR. While the linter does not
 * accept a human pass, the edit and export endpoints answer 409 {@code HUMAN_PASS_UNSUPPORTED} and the UI says why.
 */
@FunctionalInterface
public interface HumanPassGate {

    /** What the user is told while edits and exports are off. */
    String UNSUPPORTED = "The linter does not accept a human pass yet: your skill needs the SKL-2 change";

    /** Why edits and exports are off, or empty when the linter accepts a human pass. */
    Optional<String> refusal();
}
