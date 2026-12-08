package dev.joao.skeptic.findings.anchors;

import dev.joao.skeptic.core.model.CommitSha;

/**
 * The commits a PR's anchors are pinned to: {@code HEAD} anchors at {@code head}, {@code BASE} anchors at
 * {@code mergeBase} (core decision: BASE means the merge-base).
 */
public record Heads(CommitSha head, CommitSha mergeBase) {}
