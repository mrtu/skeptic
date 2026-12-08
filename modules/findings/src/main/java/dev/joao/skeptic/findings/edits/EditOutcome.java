package dev.joao.skeptic.findings.edits;

import java.util.List;

/** The result of an edit, an add or an undo: recorded, or refused with reasons. A refusal changes nothing. */
public sealed interface EditOutcome {

    /** The edit is stored as pending. For an undo, the edit that was undone. */
    record Recorded(PendingEdit edit) implements EditOutcome {}

    /**
     * The edit was refused.
     *
     * @param refusal which kind of refusal, for the HTTP status
     * @param reasons one human-readable reason per problem, never empty
     */
    record Refused(Refusal refusal, List<String> reasons) implements EditOutcome {
        public Refused {
            reasons = List.copyOf(reasons);
            if (reasons.isEmpty()) {
                throw new IllegalArgumentException("a refusal needs a reason");
            }
        }

        public Refused(Refusal refusal, String reason) {
            this(refusal, List.of(reason));
        }
    }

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
