package dev.joao.skeptic.findings.edits;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import java.util.List;

/**
 * The user's edits of findings (DESIGN §7.8). Each edit is stored as pending, with who made it and when, until an
 * {@link dev.joao.skeptic.findings.export.Exporter export} writes it into the review file. Until then it can be
 * undone. Nothing here touches the review file.
 *
 * <p>Which edits a finding takes:
 *
 * <ul>
 *   <li>In the review file ({@code OPEN} or {@code REGRESSED}): void, severity, text.
 *   <li>A draft the agent submitted but did not write: accept, severity, text. Its severity and text edits are written
 *       only when it is accepted, and stay pending until then.
 *   <li>A finding the user added and has not exported: severity, text, and undo of the add, which removes it.
 *   <li>Closed ({@code FIXED}, {@code NOT_RELEVANT}, {@code VOIDED}): none.
 * </ul>
 *
 * A finding has at most one pending edit of each kind. A new severity or text edit replaces the pending one (a text
 * edit keeps the fields it does not change). A second accept or void is refused.
 *
 * <p>Implementation: {@code FindingsModule.pendingEdits}. Thread-safe: every write is one transaction.
 */
public interface PendingEdits {
    /** The longest title, as the OpenAPI {@code NewFinding} and {@code FindingEdit} allow. */
    int TITLE_MAX = 200;

    /** The longest {@code Where}, {@code What}, {@code Failure} or {@code Rule} value, one line each. */
    int FIELD_MAX = 2_000;

    /** The longest void reason. */
    int REASON_MAX = 1_000;

    /**
     * Accepts a draft the agent submitted, so the next export writes it with the next free id for its letter and this
     * text. A draft carries no {@code What}, {@code Failure} or {@code Rule}, so the user gives them here.
     */
    EditOutcome accept(FindingKey finding, FindingText text, String by);

    /** Voids a finding in the review file. The export removes it from Findings and logs it as Voided with the reason. */
    EditOutcome voidFinding(FindingKey finding, String reason, String by);

    /** Changes the severity. The export keeps the id and its section and records the change as a log row. */
    EditOutcome changeSeverity(FindingKey finding, Severity to, String by);

    /**
     * Changes some of the finding's text: at least one field. The export replaces those fields in the finding block and
     * leaves the others.
     */
    EditOutcome editText(FindingKey finding, EditPayload.Text fields, String by);

    /** Adds a finding at an anchor: a {@code HUMAN} draft with no file id, and its pending {@code ADD} edit. */
    EditOutcome add(PrNumber pr, HumanFinding finding, String by);

    /**
     * Undoes a pending edit. Undoing an add removes the finding and every pending edit of it. An exported, undone or
     * replaced edit can't be undone.
     */
    EditOutcome undo(EditId edit, String by);

    /** The pending edits of a PR, oldest first. */
    List<PendingEdit> pending(PrNumber pr);

    /** The pending edits of one finding, oldest first. */
    List<PendingEdit> pending(FindingKey finding);

    /**
     * The edits of a PR that are no longer pending (exported, undone, replaced or lapsed), the most recently closed
     * first, with who closed them, when, and why for a lapsed one (wave M2c review, F13-2).
     */
    List<ClosedEdit> closed(PrNumber pr);

    /** The closed edits of one finding, the most recently closed first. */
    List<ClosedEdit> closed(FindingKey finding);
}
