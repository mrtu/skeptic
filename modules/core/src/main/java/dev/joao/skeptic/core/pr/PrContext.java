package dev.joao.skeptic.core.pr;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.List;

/**
 * Typed PR context metadata, replacing the opaque {@code contextJson}. Contains metadata, CI
 * checks, threads, Linear issues and merge-base from the sync snapshot (DESIGN §6.1).
 *
 * @param pr PR number
 * @param title PR title
 * @param author PR author
 * @param body PR body
 * @param state PR state (e.g. open, closed, merged)
 * @param baseRef base branch name
 * @param mergeBase merge-base commit
 * @param stackParents PRs this one is stacked on, nearest first
 * @param linearIds Linear issue IDs linked to the PR
 * @param ciChecks CI checks from the PR
 * @param threads review threads
 */
public record PrContext(
        PrNumber pr,
        String title,
        String author,
        String body,
        String state,
        String baseRef,
        CommitSha mergeBase,
        List<PrNumber> stackParents,
        List<String> linearIds,
        List<CiCheck> ciChecks,
        List<ReviewThread> threads) {
    public PrContext {
        stackParents = List.copyOf(stackParents);
        linearIds = List.copyOf(linearIds);
        ciChecks = List.copyOf(ciChecks);
        threads = List.copyOf(threads);
    }
}
