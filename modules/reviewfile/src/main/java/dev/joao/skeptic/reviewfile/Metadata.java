package dev.joao.skeptic.reviewfile;

import dev.joao.skeptic.core.model.PrNumber;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * Typed metadata extracted from a review file's metadata table.
 *
 * @param pr the pull request number
 * @param reviewedAtHead the 40-character commit SHA that was reviewed
 * @param headCommitted when the head commit was made
 * @param baseBranch the base branch name
 * @param baseSha the merge-base SHA
 * @param stackPosition stack position description
 * @param reviewPerformed date the review was performed
 * @param skillVersion skill version date
 * @param verdict the verdict (Approve, Request Changes, Needs Discussion)
 */
public record Metadata(
        PrNumber pr,
        String reviewedAtHead,
        Optional<OffsetDateTime> headCommitted,
        Optional<String> baseBranch,
        Optional<String> baseSha,
        Optional<String> stackPosition,
        Optional<LocalDate> reviewPerformed,
        Optional<LocalDate> skillVersion,
        Optional<String> verdict) {}
