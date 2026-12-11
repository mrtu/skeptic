package dev.joao.skeptic.findings.edits;

import java.util.List;
import java.util.Optional;

/** The result of an edit, an add or an undo: recorded, or refused with reasons. A refusal changes nothing. */
public sealed interface EditOutcome {

    /** The edit is stored as pending. For an undo, the edit that was undone. */
    record Recorded(PendingEdit edit) implements EditOutcome {}

    /**
     * The edit was refused.
     *
     * @param refusal which kind of refusal, for the HTTP status
     * @param reasons one human-readable reason per problem, never empty
     * @param code the problem code the API answers with, for a refusal the client acts on: {@link #PROPOSAL_STALE}
     *     or {@link #REOPEN_NEEDS_NEW_ID}
     */
    record Refused(Refusal refusal, List<String> reasons, Optional<String> code) implements EditOutcome {
        public Refused {
            reasons = List.copyOf(reasons);
            if (reasons.isEmpty()) {
                throw new IllegalArgumentException("a refusal needs a reason");
            }
        }

        public Refused(Refusal refusal, List<String> reasons) {
            this(refusal, reasons, Optional.empty());
        }

        public Refused(Refusal refusal, String reason) {
            this(refusal, List.of(reason));
        }
    }

    /**
     * A proposal's finding changed since the agent proposed it, and the accept did not confirm it (finding-threads
     * §3.1, Q8): a 409 the client answers by showing what changed and asking again.
     */
    String PROPOSAL_STALE = "PROPOSAL_STALE";

    /**
     * The user's linter does not accept a closed id coming back (§3.3), so a reopen under the same id cannot be
     * exported: the client offers to add the finding again with a new id ({@link PendingEdits#reopenAsNew}).
     */
    String REOPEN_NEEDS_NEW_ID = "REOPEN_NEEDS_NEW_ID";

    /** Why an edit was refused. */
    enum Refusal {
        /** No such finding or edit (404). */
        NOT_FOUND,
        /** The input breaks a rule: blank, too long, lines that do not exist (400). */
        INVALID,
        /** Not allowed in the finding's or edit's state, for example voiding a voided finding (409). */
        CONFLICT
    }
}
