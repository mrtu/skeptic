package dev.joao.skeptic.overlay.propose;

import java.util.Locale;

/** Where a queued overlay finding stands (DESIGN §12 {@code overlay_finding_out.status}). */
public enum FindingOutStatus {
    /** Waiting for the end of its job, when WF-6 imports it. */
    QUEUED,
    /** Imported with {@code overlay findings import}, with the overlay's id when known. Final. */
    IMPORTED,
    /** Not imported: the job failed, verify rejected it, or it no longer validated. Final. */
    SKIPPED;

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static FindingOutStatus ofKey(String key) {
        return valueOf(key.toUpperCase(Locale.ROOT));
    }
}
