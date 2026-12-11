package dev.joao.skeptic.overlay.propose;

import dev.joao.skeptic.core.model.CommitSha;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The result of validating a proposal against the overlay checkout's head (DESIGN §10).
 *
 * @param checkedAt the overlay commit the checks ran at, the checkout's head, when it was known
 * @param problems rules the proposal breaks, each with how to fix it. Text quotes the proposal: render it as text
 * @param notRun checks that could not run, such as the symbol and edge checks when the overlay commit is not indexed.
 *     They run again on approve
 * @param conflicts existing overlay content the proposal duplicates
 * @param normalized the proposal as it would be applied, as JSON: repository paths with a leading {@code /}, lines in
 *     overlay-commit numbering, entry names resolved, ids computed. Present when the checks that produce it ran
 * @param shown what the user sees beside the proposal, such as a flagged entry's contract and the cited line
 */
public record Validation(
        Optional<CommitSha> checkedAt,
        List<String> problems,
        List<String> notRun,
        List<Conflict> conflicts,
        Optional<String> normalized,
        Map<String, String> shown) {
    public Validation {
        problems = List.copyOf(problems);
        notRun = List.copyOf(notRun);
        conflicts = List.copyOf(conflicts);
        shown = Map.copyOf(shown);
    }

    /**
     * {@code FAILED} on a problem or a conflict the user has not chosen to replace, else {@code INCOMPLETE} when a
     * check did not run, else {@code OK}.
     */
    public Outcome outcome() {
        if (!problems.isEmpty() || conflicts.stream().anyMatch(c -> !c.replaced())) {
            return Outcome.FAILED;
        }
        return notRun.isEmpty() ? Outcome.OK : Outcome.INCOMPLETE;
    }

    /** Whether every check ran and passed: the only state in which a proposal may be approved or a finding imported. */
    public boolean ok() {
        return outcome() == Outcome.OK;
    }

    /** How a validation ended. */
    public enum Outcome {
        OK,
        FAILED,
        INCOMPLETE
    }
}
