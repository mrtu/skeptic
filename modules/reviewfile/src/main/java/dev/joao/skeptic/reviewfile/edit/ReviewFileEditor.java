package dev.joao.skeptic.reviewfile.edit;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.internal.edit.FindingEditor;
import dev.joao.skeptic.reviewfile.internal.edit.LogEntryAppender;
import dev.joao.skeptic.reviewfile.internal.edit.MetadataEditor;
import dev.joao.skeptic.reviewfile.internal.edit.VerdictEditor;
import java.util.List;
import java.util.NavigableSet;
import java.util.Optional;

/**
 * Pure editor operations on a parsed review file (DESIGN §7.8). Each takes a {@link ReviewFile} and
 * returns a new one in an {@link EditResult}. An operation replaces, inserts or removes only the blocks it
 * targets. Every other block, unknown content included, is the same block, so the writer reproduces it
 * byte for byte.
 *
 * <p>The operations follow the skill's {@code review_lint.py} rules and refuse an edit that would break
 * one. Some rules span several blocks, so a single operation can leave a file that only lints once the
 * pass is complete. An export applies them in this order:
 *
 * <ol>
 *   <li>{@link #insertFinding} for each new finding, {@link #removeFinding} for each finding whose new
 *       disposition is Fixed, Not relevant or Voided, {@link #setStatus} for each Regressed one
 *   <li>{@link #setReviewedAtHead}, {@link #setBaseSha} and {@link #setMetadataRow} for the metadata, and
 *       {@link #setVerdict} if the verdict changes
 *   <li>{@link #appendLogEntry} with one row for each of {@link #idsNeedingRows}, which also applies
 *       severity changes and sets each listed finding's {@code Status} to its row
 * </ol>
 */
public final class ReviewFileEditor {

    private ReviewFileEditor() {}

    /**
     * Appends a Review log entry as the newest. Refused unless the rows follow the rules for the newest
     * entry: exactly one row for every id in the file (R022), a rationale in each (R025), Open or Regressed
     * rows for exactly the findings in the Findings section (R024), no id the file has not seen (R041),
     * and a date not before the current newest entry (R021). An {@code initial review} must be the first
     * entry. A row with a new severity records a severity change: the finding keeps its id and section,
     * gets a {@code Severity} line, and the row's rationale names the change. If the file has no Review
     * log section, one is added after the Findings section.
     */
    public static EditResult<ReviewFile> appendLogEntry(ReviewFile file, NewLogEntry entry) {
        return LogEntryAppender.append(file, entry);
    }

    /**
     * Removes a finding block from the Findings section, as a finding whose disposition becomes Fixed, Not
     * relevant or Voided does. Its id stays in the log. A severity heading left with no findings is
     * removed too.
     */
    public static EditResult<ReviewFile> removeFinding(ReviewFile file, FindingFileId id) {
        return FindingEditor.remove(file, id);
    }

    /**
     * Inserts a finding at the end of its severity section, creating the section in severity order if
     * needed, with the next free id for its letter: one above the highest number used with that letter
     * anywhere in the file, so ids are never reused (R042).
     */
    public static EditResult<InsertedFinding> insertFinding(ReviewFile file, NewFinding finding) {
        return FindingEditor.insert(file, finding);
    }

    /**
     * Writes a closed finding back into the Findings section under its own id, from the text of its block as the file
     * last had it, kept as it is: Markdown, code fences and continuation lines included. It goes at the end of the
     * section of the id's letter, as an id keeps its letter's section for life (R014) whatever its severity now, with
     * {@code Status: Open}. Refused unless the text reads as exactly one finding block with that id, and the file has
     * no finding with it.
     */
    public static EditResult<ReviewFile> reinsertFinding(ReviewFile file, FindingFileId id, String block) {
        return FindingEditor.reinsert(file, id, block);
    }

    /**
     * The block {@link #insertFinding} would write for {@code finding}, given the id {@code id}, for {@link
     * #reinsertFinding} when the finding's own block is not known. Refused when a field cannot be written as one line.
     */
    public static EditResult<String> findingBlock(FindingFileId id, NewFinding finding) {
        return FindingEditor.blockText(id, finding);
    }

    /** The id {@link #insertFinding} would assign, or empty if the metadata has no PR number. */
    public static Optional<FindingFileId> nextFreeId(ReviewFile file, Severity severity) {
        return FindingEditor.nextFreeId(file, severity);
    }

    /** Sets a finding's {@code Status} to Open or Regressed, the only statuses the Findings section holds. */
    public static EditResult<ReviewFile> setStatus(ReviewFile file, FindingFileId id, Disposition status) {
        return FindingEditor.setStatus(file, id, status);
    }

    /**
     * Replaces the value of a metadata row, keeping its key cell. The value is one line of Markdown without
     * {@code |}. Refused if the row does not exist.
     */
    public static EditResult<ReviewFile> setMetadataRow(ReviewFile file, String key, String value) {
        return MetadataEditor.setRow(file, key, value);
    }

    /**
     * Sets the verdict: the metadata {@code Verdict} row and the {@code Verdict} section together, the
     * section as {@code **Approve.** <justification>}. The newest log entry carries its own verdict in its
     * heading. Refused unless the file has exactly one Verdict section and a Verdict row, and the
     * justification is one line.
     */
    public static EditResult<ReviewFile> setVerdict(ReviewFile file, Verdict verdict, String justification) {
        return VerdictEditor.set(file, verdict, justification);
    }

    /** Sets the {@code Reviewed at head} row to the full SHA in backticks. */
    public static EditResult<ReviewFile> setReviewedAtHead(ReviewFile file, CommitSha head) {
        return setMetadataRow(file, "Reviewed at head", "`" + head.hex() + "`");
    }

    /** Sets the {@code Base SHA} row to the full SHA in backticks. */
    public static EditResult<ReviewFile> setBaseSha(ReviewFile file, CommitSha base) {
        return setMetadataRow(file, "Base SHA", "`" + base.hex() + "`");
    }

    /**
     * The ids a new log entry needs a row for: every id in the file, findings and log alike (R022). Ids the
     * lint counts but that do not parse as a {@link FindingFileId} are left out, and an entry for such a
     * file is refused.
     */
    public static NavigableSet<FindingFileId> idsNeedingRows(ReviewFile file) {
        return LogEntryAppender.idsNeedingRows(file);
    }

    /** The ids of the findings in the Findings section, in file order. */
    public static List<FindingFileId> findingIds(ReviewFile file) {
        return file.blocks().stream()
                .filter(FindingBlock.class::isInstance)
                .map(b -> ((FindingBlock) b).id())
                .toList();
    }
}
