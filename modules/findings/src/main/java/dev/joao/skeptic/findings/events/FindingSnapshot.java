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
import java.util.Optional;

/**
 * A finding's state before or after an event (OpenAPI {@code FindingSnapshot}), as the store holds it, at most 16 KiB
 * as JSON. Text quotes the review file and the agent, so it is untrusted.
 *
 * <p>The store keeps a finding's title and the {@code Where} its last merge or export wrote, not its {@code What},
 * {@code Failure} or {@code Rule}, which live in the review file: those three are empty until the store keeps them.
 *
 * @param where the {@code Where} the last merge or export stored ({@code finding.merged_where})
 * @param anchor the primary anchor, empty for a finding with none
 * @param truncated some text was cut to keep the snapshot within 16 KiB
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
        boolean truncated) {

    /**
     * The primary anchor.
     *
     * @param state what a re-review did to it, empty for an anchor as stated or placed at its own head
     */
    public record SnapshotAnchor(
            CommitSha commit, RepoPath path, Side side, LineRange lines, Optional<AnchorStatus> state) {}

    /** The same state but for the primary anchor. */
    public boolean sameButAnchor(FindingSnapshot other) {
        return withoutAnchor().equals(other.withoutAnchor());
    }

    private FindingSnapshot withoutAnchor() {
        return new FindingSnapshot(
                status, severity, fileId, origin, title, where, what, failure, rule, Optional.empty(), truncated);
    }
}
