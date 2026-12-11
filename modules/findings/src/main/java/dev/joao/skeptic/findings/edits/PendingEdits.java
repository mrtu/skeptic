package dev.joao.skeptic.findings.edits;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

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

    // THR-2: the agent's proposals (finding-threads §3)

    /** Who a proposal is by until the user accepts it. */
    String AGENT = "agent";

    /** The longest rationale of a proposal, and of a rejection's reason. */
    int RATIONALE_MAX = 1_000;

    /** The most proposals one {@code ASK} job may make, one of each {@code ProposalKind}. */
    int MAX_PROPOSALS_PER_JOB = 5;

    /**
     * Stores the agent's proposal as an edit in the state {@code PROPOSED}, which changes nothing until the user accepts
     * it. It meets every rule a user's edit of its kind meets, with the same reasons, and more: a rationale, at most
     * {@link #MAX_PROPOSALS_PER_JOB} per job and one of each kind, a void only of an open finding and a reopen only of
     * a closed one whose text Skeptic kept. Text, severity and anchor proposals may be made of a closed finding: they
     * are accepted once it is reopened. A reopen's text is the stored one, whatever the payload carries.
     *
     * @param payload what it changes: {@code VOID}, {@code SEVERITY}, {@code TEXT} (with {@code RELATED} anchors for
     *     evidence), {@code ANCHOR} or {@code REOPEN}
     * @param rationale why, untrusted, line breaks kept
     * @param job the {@code ASK} job
     * @param message the agent's reply that justified it, when already known. The sink sets it when the job is sealed
     * @return the proposal recorded, or refused with fix-it reasons the agent can act on
     */
    default EditOutcome propose(
            FindingKey finding, EditPayload payload, String rationale, JobId job, Optional<String> message) {
        return propose(finding, payload, rationale, job, message, Optional.empty());
    }

    /**
     * {@link #propose(FindingKey, EditPayload, String, JobId, Optional)} at the PR head the job pinned, which its
     * {@code PROPOSAL_MADE} event records (T1-4).
     */
    EditOutcome propose(
            FindingKey finding,
            EditPayload payload,
            String rationale,
            JobId job,
            Optional<String> message,
            Optional<CommitSha> head);

    /**
     * Accepts a proposal: it becomes an ordinary pending edit by {@code by}, with every rule of a user's edit. It
     * replaces the user's pending edit of its kind ({@code REPLACED}), a text or anchor proposal over it with {@code
     * Text.over}. A proposal whose finding changed since is refused {@code CONFLICT} with code {@link
     * EditOutcome#PROPOSAL_STALE} unless {@code confirmStale}. A reopen the user's linter cannot take under the same
     * id is refused with {@link EditOutcome#REOPEN_NEEDS_NEW_ID}.
     */
    default EditOutcome accept(EditId proposal, String by, boolean confirmStale) {
        return accept(proposal, by, confirmStale, Optional.empty());
    }

    /**
     * {@link #accept(EditId, String, boolean)}, with the {@link #staleDigest digest} of the differences the user was
     * shown (C-1). With {@code confirmStale} and a digest, a proposal whose differences moved since they were shown is
     * refused {@link EditOutcome#PROPOSAL_STALE} again, so a confirmation never covers a change the user did not see.
     */
    EditOutcome accept(EditId proposal, String by, boolean confirmStale, Optional<String> staleDigest);

    /**
     * The digest of a proposal's {@link Proposal#changedSince() differences}, as a client computes it from {@code
     * staleChanges}: the lower-case hex SHA-256 of the differences in order, each followed by a line feed, in UTF-8.
     * The digest of none is that of the empty string.
     */
    static String staleDigest(List<String> changes) {
        StringBuilder joined = new StringBuilder();
        for (String change : changes) {
            joined.append(change).append('\n');
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(joined.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing", e);
        }
    }

    /** One proposal still waiting for the user, with what changed since it was made. Empty for any other edit. */
    Optional<Proposal> proposal(EditId proposal);

    /**
     * Lapses every proposal of an {@code ASK} job still waiting ({@code REPLACED} with {@code reason}, a {@code
     * PROPOSAL_LAPSED} event by Skeptic per finding), so none of them can be accepted: for a job a safety check
     * stopped, or one the app stopped mid-turn (T4-2, T4-5). Proposals already decided are left alone.
     *
     * @return how many proposals lapsed
     */
    int lapseProposals(JobId job, String reason);

    /** Rejects a proposal, keeping the reason the user gave. */
    EditOutcome reject(EditId proposal, String by, Optional<String> reason);

    /** The PR's proposals still waiting for the user, oldest first, each with what changed since. */
    List<Proposal> proposals(PrNumber pr);

    /** The finding's proposals still waiting for the user, oldest first. */
    List<Proposal> proposals(FindingKey finding);

    /**
     * The finding's text as the review file last had it in the Findings section, which a reopen writes back. Empty for
     * a finding Skeptic never saw there (one closed before its first merge, a draft).
     */
    Optional<FindingText> storedText(FindingKey finding);

    /**
     * The finding the client offers to add when a reopen needs a new id ({@link EditOutcome#REOPEN_NEEDS_NEW_ID},
     * finding-threads §3.3): the closed finding's stored text with "Reopens &lt;id&gt;." leading its {@code What}, at
     * its primary anchor. Pass it to {@link #add} once the user confirms. Empty for a finding that is not closed, or has
     * no stored text, file id or primary anchor.
     */
    Optional<HumanFinding> reopenAsNew(FindingKey closed);
}
