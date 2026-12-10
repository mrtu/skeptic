package dev.joao.skeptic.findings.draft;

import dev.joao.skeptic.core.model.PrNumber;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The GitHub review the user prepares for each PR (UX §5, L2). Skeptic never posts it (N2): the user copies it or
 * opens GitHub. One current draft per PR, written for one head.
 *
 * <ul>
 *   <li><b>Generated</b> on the first read, at the latest synced head, from the promoted review file: the body from its
 *       Summary and Verdict sections as written, the event from the verdict, and a line comment per open or regressed
 *       blocker and warning at its primary anchor. Suggestions and nits go in the body, as do findings with no anchor
 *       a comment can take (not at that head, or not in the PR's changed files). With no review file, an empty draft.
 *       Pending human-pass decisions count already: a finding voided is left out, and a severity or text edit is
 *       applied (wave UXa review, UX5-4).
 *   <li><b>Refreshed</b> on a read while the user has not touched it (every part the agent's, nothing posted, no
 *       generated comment deleted) and the review file, the pending human-pass edits (wave UXb review, F25-2) or the
 *       latest head is not the one it was generated for. A touched draft is kept and says {@link
 *       ReviewDraft#reviewChanged()} instead (UX5-2).
 *   <li><b>Saved</b> whole with the version read. Text that differs from what was generated becomes {@code EDITED},
 *       text the user added is {@code HUMAN}. Control characters other than tab and newline are removed. Markdown is
 *       never rewritten.
 *   <li><b>Regenerated</b> on request: the agent's parts are rebuilt from the review file as it is now, every edited
 *       and human part is kept, and a generated comment the user deleted stays deleted. A new comment that does not fit
 *       under {@link #COMMENTS_MAX} is named in {@link Regeneration.Regenerated#dropped()}.
 *   <li><b>Outdated</b> once a newer head is synced: served as written with each comment's state and lines at the
 *       latest head, never moved silently. A save may move it to the latest head: a comment the client sends back at
 *       its old lines is carried to its lines there, keeping its origin, and a move that would leave a comment whose
 *       lines are gone at the new head is refused (UX5-1).
 * </ul>
 *
 * <p>Implementation: {@code FindingsModule.reviewDrafts}. Thread-safe: every write is one transaction that checks the
 * version.
 */
public interface ReviewDrafts {
    /** GitHub's limit on a review body or a comment, in characters (code points). */
    int TEXT_MAX = 65_536;

    /** GitHub's limit on comments in one review. */
    int COMMENTS_MAX = 200;

    /** What a comment id may be (OpenAPI {@code DraftComment.id}). */
    Pattern COMMENT_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    /** The PR's current draft, generated and stored on the first read. Empty when the PR was never synced. */
    Optional<ReviewDraft> get(PrNumber pr);

    /** Stores the whole draft when {@code input.version()} is the current one. */
    SaveResult save(DraftInput input);

    /** Rebuilds the agent's parts from the review file as it is now, when {@code version} is the current one. */
    Regeneration regenerate(PrNumber pr, long version);
}
