package dev.joao.skeptic.core.facts;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.pr.PrSnapshot;

/**
 * Context provided to a {@link FactProvider} when computing facts.
 *
 * @param scope the review scope with PR, base and head commits
 * @param snapshot the PR snapshot from sync
 * @param diff the diff between base and head
 */
public record FactContext(ReviewScope scope, PrSnapshot snapshot, PrDiff diff) {}
