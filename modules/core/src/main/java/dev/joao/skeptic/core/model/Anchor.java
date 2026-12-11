package dev.joao.skeptic.core.model;

import java.util.Optional;

/**
 * Lines a finding points at, pinned to a commit and side.
 *
 * @param quotedSha256 SHA-256 (lowercase hex) of the quoted lines joined with {@code \n}, used to detect
 *     drift when the anchor is mapped to another commit
 * @param derived true when Skeptic computed the anchor (for example by mapping it to a newer head) rather
 *     than the agent or the user stating it
 */
public record Anchor(
        CommitSha commit,
        RepoPath path,
        Side side,
        LineRange lines,
        String quotedSha256,
        AnchorRole role,
        boolean derived) {
    public Anchor {
        Checks.require(quotedSha256.matches("[0-9a-f]{64}"), "quotedSha256 must be lowercase hex SHA-256");
    }

    /**
     * The anchor's lines as a {@link CodeRef} at its commit and side ({@code docs/design/code-refs-and-annotations.md}
     * §2.7). Empty for the rare anchor a ref cannot hold: a path git accepts but a ref refuses (a control, bidi or
     * zero-width character, more than {@value CodeRef#PATH_MAX} code points) or lines beyond a ref's bounds (past
     * line {@value CodeRef#LINE_MAX}, more than {@value CodeRef#SPAN_MAX} of them). Such an anchor is shown as text.
     */
    public Optional<CodeRef> ref() {
        try {
            return Optional.of(CodeRef.lines(commit, side, path, lines));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
