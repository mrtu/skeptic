package dev.joao.skeptic.findings.draft;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import java.util.Optional;

/**
 * A line comment at the draft's head, tied to a finding or free-standing. Its body is untrusted Markdown, stored as
 * given apart from control characters.
 *
 * @param id stable within the draft, matching {@link ReviewDrafts#COMMENT_ID}
 * @param anchorState where its lines stand at the latest synced head, present only on an outdated draft
 * @param posted ticked by the user once posted on GitHub, never checked
 * @param latestLines its lines at the latest synced head, on an outdated draft whose comment is unchanged or moved
 *     there: where a move to that head puts it (wave UXa review, UX5-1)
 */
public record DraftComment(
        String id,
        Optional<FindingKey> finding,
        RepoPath path,
        Side side,
        LineRange lines,
        String body,
        DraftOrigin origin,
        Optional<DraftAnchorState> anchorState,
        boolean posted,
        Optional<LineRange> latestLines) {

    /** A comment with no lines at another head. */
    public DraftComment(
            String id,
            Optional<FindingKey> finding,
            RepoPath path,
            Side side,
            LineRange lines,
            String body,
            DraftOrigin origin,
            Optional<DraftAnchorState> anchorState,
            boolean posted) {
        this(id, finding, path, side, lines, body, origin, anchorState, posted, Optional.empty());
    }
}
