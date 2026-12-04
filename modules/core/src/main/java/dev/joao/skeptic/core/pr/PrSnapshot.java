package dev.joao.skeptic.core.pr;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;
import java.util.List;

/**
 * What {@code sync} recorded for a PR head (DESIGN §6.1).
 *
 * @param baseTip the tip of the base branch pinned for this sync
 * @param stackParents PRs this one is stacked on, nearest first
 * @param contextJson Skeptic's own {@code pr_context.sh --json --linear} output: metadata, CI, threads, Linear
 */
public record PrSnapshot(
        PrNumber pr,
        String title,
        String author,
        String url,
        String baseRef,
        CommitSha head,
        CommitSha mergeBase,
        CommitSha baseTip,
        Instant syncedAt,
        List<PrNumber> stackParents,
        List<String> linearIds,
        String contextJson) {
    public PrSnapshot {
        stackParents = List.copyOf(stackParents);
        linearIds = List.copyOf(linearIds);
    }
}
