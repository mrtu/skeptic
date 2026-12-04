package dev.joao.skeptic.core.pr;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;

/**
 * What {@code sync} recorded for a PR head (DESIGN §6.1).
 *
 * @param baseTip the tip of the base branch pinned for this sync
 * @param context typed PR context with metadata, CI checks, threads and Linear issues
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
        PrContext context) {}
