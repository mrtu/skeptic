package dev.joao.skeptic.findings.events;

import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.edits.EditId;
import java.util.List;
import java.util.Optional;

/**
 * A finding's state before or after an event (OpenAPI {@code FindingSnapshot}), as the store holds it, at most 16 KiB
 * as JSON. Text quotes the review file and the agent, so it is untrusted.
 *
 * <p>The store keeps a finding's title and the {@code Where} its last merge or export wrote, and since THR-2 its
 * {@code What}, {@code Failure} and {@code Rule} as the review file last had them in the Findings section: those three
 * are empty for a finding never there, and in a snapshot from before THR-2.
 *
 * @param where the {@code Where} the last merge or export stored ({@code finding.merged_where})
 * @param anchor the primary anchor, empty for a finding with none
 * @param truncated some text was cut to keep the snapshot within 16 KiB
 * @param pendingEdits the ids of the finding's pending edits then, oldest first, which a rollback reads as part of its
 *     state (THR-2). Empty when unknown: a snapshot from before THR-2
 * @param related the related anchors, evidence included, in position order (FIX-34, THR review T1-2), so an event that
 *     only adds or drops one shows a change. Empty for a finding with none, and in a snapshot from before FIX-34
 */
public record FindingSnapshot(
        FindingStatus status,
        Severity severity,
        Optional<FindingFileId> fileId,
        FindingOrigin origin,
        String title,
        Optional<String> where,
        Optional<String> what,
        Optional<String> failure,
        Optional<String> rule,
        Optional<SnapshotAnchor> anchor,
        boolean truncated,
        Optional<List<EditId>> pendingEdits,
        List<SnapshotAnchor> related) {

    public FindingSnapshot {
        pendingEdits = pendingEdits.map(List::copyOf);
        related = List.copyOf(related);
    }

    /** A snapshot without related anchors. */
    public FindingSnapshot(
            FindingStatus status,
            Severity severity,
            Optional<FindingFileId> fileId,
            FindingOrigin origin,
            String title,
            Optional<String> where,
            Optional<String> what,
            Optional<String> failure,
            Optional<String> rule,
            Optional<SnapshotAnchor> anchor,
            boolean truncated,
            Optional<List<EditId>> pendingEdits) {
        this(
                status,
                severity,
                fileId,
                origin,
                title,
                where,
                what,
                failure,
                rule,
                anchor,
                truncated,
                pendingEdits,
                List.of());
    }

    /** A snapshot that does not say which edits were pending. */
    public FindingSnapshot(
            FindingStatus status,
            Severity severity,
            Optional<FindingFileId> fileId,
            FindingOrigin origin,
            String title,
            Optional<String> where,
            Optional<String> what,
            Optional<String> failure,
            Optional<String> rule,
            Optional<SnapshotAnchor> anchor,
            boolean truncated) {
        this(status, severity, fileId, origin, title, where, what, failure, rule, anchor, truncated, Optional.empty());
    }

    /**
     * The primary anchor.
     *
     * @param state what a re-review did to it, empty for an anchor as stated or placed at its own head
     * @param quotedSha256 the hash of the lines it quoted, which a rollback restores the anchor with (THR-2). Empty in
     *     a snapshot from before THR-2
     */
    public record SnapshotAnchor(
            CommitSha commit,
            RepoPath path,
            Side side,
            LineRange lines,
            Optional<AnchorStatus> state,
            Optional<String> quotedSha256) {

        /** An anchor whose quoted lines' hash is not known. */
        public SnapshotAnchor(
                CommitSha commit, RepoPath path, Side side, LineRange lines, Optional<AnchorStatus> state) {
            this(commit, path, side, lines, state, Optional.empty());
        }
    }

    /** The same state but for the anchors, primary and related: what a carry to a new head moves. */
    public boolean sameButAnchor(FindingSnapshot other) {
        return withoutAnchor().equals(other.withoutAnchor());
    }

    private FindingSnapshot withoutAnchor() {
        return new FindingSnapshot(
                status,
                severity,
                fileId,
                origin,
                title,
                where,
                what,
                failure,
                rule,
                Optional.empty(),
                truncated,
                pendingEdits,
                List.of());
    }
}
