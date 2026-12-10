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
        boolean outdated) {
    public ReviewDraft {
        comments = List.copyOf(comments);
    }
}
