package dev.joao.skeptic.findings.draft;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import java.util.List;
import java.util.Optional;

/**
 * The whole draft as the user saves it. Origins, {@code outdated}, {@code generatedFrom} and anchor states are not
 * the client's to say: the store works them out.
 *
 * @param head the draft's own head, or the latest synced head to move the draft there
 * @param version the version the client read
 */
public record DraftInput(
        PrNumber pr, CommitSha head, long version, DraftEvent event, String body, List<Comment> comments) {
    public DraftInput {
        comments = List.copyOf(comments);
    }

    /** One line comment as the user saves it. A new one carries an id of the client's choosing. */
    public record Comment(
            String id,
            Optional<FindingKey> finding,
            RepoPath path,
            Side side,
            LineRange lines,
            String body,
            boolean posted) {}
}
