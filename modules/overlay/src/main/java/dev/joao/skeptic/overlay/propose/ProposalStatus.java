package dev.joao.skeptic.overlay.propose;

import java.util.Locale;

/** Where a learn, flow or flag proposal stands (DESIGN §12 {@code overlay_proposal.status}). */
public enum ProposalStatus {
    /** Waiting for the user. Editable, and replaceable when it conflicts. */
    PROPOSED,
    /** The user approved it with a validation that was {@code ok}. WF-6 applies it. */
    APPROVED,
    /** Applied to the overlay, with the {@code repo-overlays} commit when one was made. Final. */
    APPLIED,
    /** The user rejected it. Final. */
    REJECTED;

    /** The lower-case name stored in the database. */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static ProposalStatus ofKey(String key) {
        return valueOf(key.toUpperCase(Locale.ROOT));
    }
}
