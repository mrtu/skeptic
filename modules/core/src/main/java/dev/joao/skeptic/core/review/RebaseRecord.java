package dev.joao.skeptic.core.review;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;

/**
 * One {@code rebase_check.sh} verdict, recorded by sync (UX §3.1).
 *
 * @param pr the PR
 * @param from the head the previous review was written at (its {@code Reviewed at head})
 * @param to the newly synced head that was checked against {@code from}
 * @param result what the check decided
 * @param recordedAt when sync recorded it
 */
public record RebaseRecord(PrNumber pr, CommitSha from, CommitSha to, RebaseResult result, Instant recordedAt) {}
