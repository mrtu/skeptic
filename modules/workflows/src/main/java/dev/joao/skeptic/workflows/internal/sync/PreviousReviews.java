package dev.joao.skeptic.workflows.internal.sync;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.workflows.internal.review.ReviewFiles;
import dev.joao.skeptic.workflows.internal.sync.SyncParams.PreviousReview;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The provenance of a PR's previous review, read from its review file the way the agent reads it on a re-review: the
 * {@code Base SHA} row is {@code --old-base} and the {@code Reviewed at head} row is {@code --old-head} of
 * {@code rebase_check.sh} ({@code SKILL.md}, "Establish provenance before reviewing").
 */
public final class PreviousReviews {

    private static final Pattern SHA40 = Pattern.compile("[0-9a-f]{40}");

    private PreviousReviews() {}

    /**
     * Empty when there is no review file (an initial review, where the agent runs no {@code rebase_check.sh}), or when
     * its rows hold no full SHAs.
     *
     * @throws UncheckedIOException when the directory cannot be read or holds several review files of the PR
     */
    public static Optional<PreviousReview> find(Path reviewsDir, PrNumber pr) {
        Optional<ReviewFiles.ExistingReview> existing;
        try {
            existing = ReviewFiles.existing(reviewsDir, pr);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return existing.flatMap(review -> ReviewFileParser.create()
                        .parse(review.bytes())
                        .file()
                        .map(ReviewFile::buildView)
                        .flatMap(view -> view.metadata()))
                .flatMap(PreviousReviews::provenance);
    }

    private static Optional<PreviousReview> provenance(Metadata metadata) {
        Optional<CommitSha> head = sha(metadata.reviewedAtHead());
        Optional<CommitSha> base = metadata.baseSha().flatMap(PreviousReviews::sha);
        return head.flatMap(h -> base.map(b -> new PreviousReview(b, h)));
    }

    private static Optional<CommitSha> sha(String cell) {
        String value = cell.replace("`", "").strip().toLowerCase(Locale.ROOT);
        return SHA40.matcher(value).matches() ? Optional.of(CommitSha.of(value)) : Optional.empty();
    }
}
