package dev.joao.skeptic.findings.edits;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;

/**
 * A finding the user adds. It is a {@code HUMAN} draft with no file id until an export writes it with the next free id
 * for its letter, with its text as given.
 *
 * @param location the lines the finding is about, stored as its primary anchor
 */
public record HumanFinding(Severity severity, Introduced introduced, FindingText text, Location location) {

    /**
     * Lines at a commit. {@code HEAD} lines are at the PR head the user looked at, {@code BASE} lines at its merge-base.
     * The lines must exist there: the store reads them to hash the quoted text.
     */
    public record Location(CommitSha commit, RepoPath path, Side side, LineRange lines) {}
}
