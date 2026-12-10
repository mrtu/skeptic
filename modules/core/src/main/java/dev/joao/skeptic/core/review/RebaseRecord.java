package dev.joao.skeptic.core.review;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;
import java.util.Optional;

/**
 * One {@code rebase_check.sh} verdict, recorded by sync (UX §3.1).
 *
 * @param pr the PR
 * @param from the head the previous review was written at (its {@code Reviewed at head})
 * @param to the newly synced head that was checked against {@code from}
 * @param result what the check decided
 * @param recordedAt when sync recorded it
 * @param fromBase the base the check compared {@code from} from ({@code --old-base}, the previous review's {@code Base
 *     SHA}). A carry forward refuses a verdict whose base is not the review file's (wave UXa review, UX1-7). Empty for
 *     a verdict recorded before the base was kept
 */
public record RebaseRecord(
        PrNumber pr,
        CommitSha from,
        CommitSha to,
        RebaseResult result,
        Instant recordedAt,
        Optional<CommitSha> fromBase) {

    /** A verdict whose base is not known. */
    public RebaseRecord(PrNumber pr, CommitSha from, CommitSha to, RebaseResult result, Instant recordedAt) {
        this(pr, from, to, result, recordedAt, Optional.empty());
    }
}
