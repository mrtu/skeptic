package dev.joao.skeptic.overlay.propose;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.overlay.read.OverlayReader;
import java.nio.file.Path;

/**
 * What the validators read, never write: the overlay through its reader and its checkout's files, Skeptic's main clone
 * (blobs at the PR's commits and the overlay commit, lines mapped between them), the index, and the checkout's head.
 *
 * @param checkout the overlay checkout the reader reads, for the flows the reader does not load
 */
public record ProposalSources(
        OverlayReader reader,
        Path checkout,
        GitObjects git,
        LineMapper lines,
        CodeFacts facts,
        CheckoutHead head,
        ProposalLimits limits) {
    public ProposalSources(
            OverlayReader reader, Path checkout, GitObjects git, LineMapper lines, CodeFacts facts, CheckoutHead head) {
        this(reader, checkout, git, lines, facts, head, ProposalLimits.DEFAULT);
    }
}
