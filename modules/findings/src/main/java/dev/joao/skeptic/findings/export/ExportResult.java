package dev.joao.skeptic.findings.export;

import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.util.List;
import java.util.Map;

/**
 * What an export did. Only {@link Exported} wrote anything: every other outcome leaves the review file and the edits as
 * they were, so the edits stay pending.
 */
public sealed interface ExportResult {

    /**
     * The review file was promoted and the edits marked exported.
     *
     * @param edits the edits written, oldest first
     * @param newIds the id each added or accepted finding got, in the order they were written
     * @param lapsed edits of findings the file has closed, which this export closed instead of writing (W-2)
     */
    record Exported(List<EditId> edits, Map<FindingKey, FindingFileId> newIds, List<Lapsed> lapsed)
            implements ExportResult {
        public Exported {
            edits = List.copyOf(edits);
            newIds = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(newIds));
            lapsed = List.copyOf(lapsed);
        }

        /** An export where no edit lapsed. */
        public Exported(List<EditId> edits, Map<FindingKey, FindingFileId> newIds) {
            this(edits, newIds, List.of());
        }
    }

    /**
     * No edit could be written. Edits of drafts nobody accepted stay pending and do not count.
     *
     * @param waiting how many pending edits wait for an accept
     * @param lapsed edits of findings the file has closed, which this export closed (W-2)
     */
    record NothingPending(int waiting, List<Lapsed> lapsed) implements ExportResult {
        public NothingPending {
            lapsed = List.copyOf(lapsed);
        }

        public NothingPending(int waiting) {
            this(waiting, List.of());
        }
    }

    /**
     * An edit of a finding the review file has closed since the edit was made, such as a void of a finding a
     * re-review fixed and removed (wave M2b review, W-2). Any export closes it as {@code REPLACED}, with the export's
     * job as {@code closed_by} and this reason in {@code pending_edit.closed_reason}, and goes on with the other edits.
     * A lapse is kept whatever the rest of the export does.
     */
    record Lapsed(EditId edit, String reason) {}

    /**
     * The review file as it is fails the lint, so it is read-only (DESIGN §7.8): a review job or the user has to fix it
     * first. The edits reach the agent through the next review's plan.
     *
     * @param errors the lint errors, warnings left out
     */
    record ReadOnly(List<LintViolation> errors) implements ExportResult {
        public ReadOnly {
            errors = List.copyOf(errors);
        }
    }

    /**
     * The exported file failed the lint, so nothing was written.
     *
     * @param errors the lint errors, warnings left out
     * @param rawOutput the linter's output
     */
    record LintFailed(List<LintViolation> errors, String rawOutput) implements ExportResult {
        public LintFailed {
            errors = List.copyOf(errors);
        }
    }

    /**
     * The review file changed on disk while the export ran, so the byte check refused to overwrite it.
     *
     * @param threeWayDiff the file as read, as found and as the export would have written it
     */
    record Conflict(String threeWayDiff) implements ExportResult {}

    /**
     * The export could not be built: no review file, a file for another PR, an edit the file no longer allows (a
     * finding a later review closed), or a linter that could not run.
     */
    record Refused(List<String> reasons) implements ExportResult {
        public Refused {
            reasons = List.copyOf(reasons);
            if (reasons.isEmpty()) {
                throw new IllegalArgumentException("a refusal needs a reason");
            }
        }
    }
}
