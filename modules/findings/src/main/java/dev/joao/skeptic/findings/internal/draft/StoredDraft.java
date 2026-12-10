package dev.joao.skeptic.findings.internal.draft;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.draft.DraftEvent;
import dev.joao.skeptic.findings.draft.DraftOrigin;
import dev.joao.skeptic.findings.draft.GeneratedFrom;
import java.util.List;
import java.util.Optional;

/**
 * A {@code review_draft} row.
 *
 * @param generated what the agent's parts were generated as: the text an origin is worked out against, and what a
 *     regenerate replaces. A generated comment missing from {@code comments} is one the user deleted
 * @param generatedEdits a digest of the pending human-pass edits the agent's parts were generated with, absent in a
 *     row written before it was kept (wave UXb review, F25-2)
 */
record StoredDraft(
        PrNumber pr,
        Heads heads,
        long version,
        DraftEvent event,
        String body,
        DraftOrigin bodyOrigin,
        List<Placed> comments,
        Optional<Generated> generated,
        Optional<GeneratedFrom> generatedFrom,
        Optional<String> generatedEdits) {
    StoredDraft {
        comments = List.copyOf(comments);
    }

    CommitSha head() {
        return heads.head();
    }

    /** This draft with other generated parts. */
    StoredDraft withGenerated(Optional<Generated> other) {
        return new StoredDraft(
                pr, heads, version, event, body, bodyOrigin, comments, other, generatedFrom, generatedEdits);
    }

    /**
     * A comment's text and place.
     *
     * @param quotedSha256 of its lines at the draft's head, as an anchor's, so the comment can be remapped
     */
    record Comment(
            String id,
            Optional<FindingKey> finding,
            RepoPath path,
            Side side,
            LineRange lines,
            String body,
            String quotedSha256) {

        /** The same text at the same place for the same finding. */
        boolean sameAs(Comment other) {
            return id.equals(other.id)
                    && finding.equals(other.finding)
                    && path.equals(other.path)
                    && side == other.side
                    && lines.equals(other.lines)
                    && body.equals(other.body);
        }
    }

    /** A comment in the draft, with who wrote it and whether the user posted it. */
    record Placed(Comment comment, DraftOrigin origin, boolean posted) {
        String id() {
            return comment.id();
        }
    }

    /** The agent's parts as generated. */
    record Generated(String body, DraftEvent event, List<Comment> comments) {
        Generated {
            comments = List.copyOf(comments);
        }

        Optional<Comment> comment(String id) {
            return comments.stream().filter(c -> c.id().equals(id)).findFirst();
        }
    }
}
