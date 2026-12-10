package dev.joao.skeptic.findings.draft;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.List;
import java.util.Optional;

/**
 * The GitHub review the user prepares for a PR (OpenAPI {@code ReviewDraft}). Text is untrusted Markdown: agent text
 * came from a run over PR content, so a client renders it sanitised and checks it before copying.
 *
 * @param head the head the draft was written for
 * @param version increases on every save and regenerate. A save or regenerate sends the version it read
 * @param generatedFrom the review file the agent's parts came from, absent when nothing was generated
 * @param outdated the draft was written for an older head than the latest synced one. Its comments then carry their
 *     {@link DraftComment#anchorState()} at the latest head
 * @param reviewChanged the PR's review file is no longer the one the agent's parts were generated from (a re-review,
 *     an export or a carry forward since), and the draft was kept because the user changed it: regenerate to take
 *     the new review (wave UXa review, UX5-2)
 * @param generatedBody the body the agent's parts give now, when the user's body differs from it, so the client can
 *     show what an edited body leaves out (UX5-3)
 */
public record ReviewDraft(
        PrNumber pr,
        CommitSha head,
        long version,
        DraftEvent event,
        String body,
        DraftOrigin bodyOrigin,
        List<DraftComment> comments,
        Optional<GeneratedFrom> generatedFrom,
        boolean outdated,
        boolean reviewChanged,
        Optional<String> generatedBody) {
    public ReviewDraft {
        comments = List.copyOf(comments);
    }

    /** A draft whose review is the one it was generated from, with no body beside the user's. */
    public ReviewDraft(
            PrNumber pr,
            CommitSha head,
            long version,
            DraftEvent event,
            String body,
            DraftOrigin bodyOrigin,
            List<DraftComment> comments,
            Optional<GeneratedFrom> generatedFrom,
            boolean outdated) {
        this(pr, head, version, event, body, bodyOrigin, comments, generatedFrom, outdated, false, Optional.empty());
    }
}
