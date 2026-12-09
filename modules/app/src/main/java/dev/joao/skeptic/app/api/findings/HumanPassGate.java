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

    /**
     * How the user is told edits and exports are off because the linter rejects a human pass. The gate adds the
     * linter's own errors (F13-4): a rejection is not always the missing SKL-2 change.
     */
    String UNSUPPORTED = "The linter rejects the human pass log entry an export writes, so edits and exports are off";

    /** Why edits and exports are off, or empty when the linter accepts a human pass. */
    Optional<String> refusal();

    /** The refusal, and whether the linter's answer is still unknown, from one answer of the probe (F17-1). */
    default State state() {
        return new State(refusal(), false);
    }

    /**
     * What {@code /api/meta} says about edits.
     *
     * @param refusal why edits and exports are off, or empty when they are on
     * @param unknown true while the linter's answer is not known: it is being probed, or could not be checked and is
     *     probed again later. The UI asks again meanwhile instead of keeping edits off until it is reloaded
     */
    record State(Optional<String> refusal, boolean unknown) {}
}
