package dev.joao.skeptic.workflows.since;

import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.workflows.internal.review.ReviewFiles;
import dev.joao.skeptic.workflows.internal.since.Interdiff;
import dev.joao.skeptic.workflows.since.SinceLastReview.AnchorState;
import dev.joao.skeptic.workflows.since.SinceLastReview.Listed;
import dev.joao.skeptic.workflows.since.SinceLastReview.PriorFinding;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Builds {@link SinceLastReview} for a PR (UX §3.4, DESIGN §6.7 tier 2): the previous review's head and base from its
 * review file, then, against a newer head and merge-base,
 *
 * <ul>
 *   <li>the rebase verdict sync recorded for the new head against the previous one ({@link RebaseVerdicts}),
 *   <li>the commits of the new head in neither the previous head nor the new merge-base ({@link CommitLog}), so a
 *       rebase lists the PR's own commits and not the base branch's, at most {@value SinceLastReview#COMMIT_LIMIT},
 *   <li>the files changed between the heads (a diff, or an interdiff after a rebase), at most
 *       {@value SinceLastReview#FILE_LIMIT},
 *   <li>each finding of the previous review with its primary anchor re-mapped to the new heads ({@link
 *       AnchorService#remapAll}): mapped is {@code UNCHANGED}, moved is {@code MOVED}, and lost is {@code
 *       CODE_CHANGED} when the file is still there at the target commit and git could map it (its own commit has the
 *       file and the two commits diff), else {@code LOST}.
 * </ul>
 *
 * <p>It reads git and the stores only, and never throws for a git failure: a list git could not read is empty and
 * marked {@link SinceLastReview.Listed#UNREAD}, never passed off as "none" or "cut".
 */
public final class SinceLastReviews {

    /**
     * What it reads.
     *
     * @param reviewsDir where the PR's review file is, as the review job finds it
     * @param commits the main clone's commit ranges
     * @param findings the findings of a PR, as {@code FindingQuery.findings} lists them
     */
    public record Ports(
            Path reviewsDir,
            CommitLog commits,
            DiffSource diffs,
            GitObjects git,
            AnchorService anchors,
            RebaseVerdicts verdicts,
            Function<PrNumber, List<FindingView>> findings) {}

    /**
     * The previous review, as its file's metadata names it.
     *
     * @param head its {@code Reviewed at head}
     * @param base its {@code Base SHA}, when the file has a full one
     */
    public record Previous(CommitSha head, Optional<CommitSha> base) {}

    private static final Pattern SHA40 = Pattern.compile("[0-9a-f]{40}");

    private final Ports ports;
    private final Interdiff interdiff;

    public SinceLastReviews(Ports ports) {
        this.ports = ports;
        this.interdiff = new Interdiff(ports.diffs(), ports.git());
    }

    /**
     * The previous review of a PR, from its review file. Empty when there is none (a first review), or its {@code
     * Reviewed at head} is not a full SHA.
     *
     * @throws IOException when the reviews directory can't be read or holds several files for the PR
     */
    public Optional<Previous> previous(PrNumber pr) throws IOException {
        Optional<ReviewFiles.ExistingReview> existing = ReviewFiles.existing(ports.reviewsDir(), pr);
        return existing.isEmpty() ? Optional.empty() : previous(existing.get().bytes());
    }

    /** The previous review a review file's bytes name. Empty when they don't parse or name no full head. */
    public static Optional<Previous> previous(byte[] reviewFile) {
        Optional<Metadata> metadata = ReviewFileParser.create()
                .parse(reviewFile)
                .file()
                .map(ReviewFile::buildView)
                .flatMap(v -> v.metadata());
        return metadata.flatMap(m -> sha(m.reviewedAtHead())
                .map(head -> new Previous(head, m.baseSha().flatMap(SinceLastReviews::sha))));
    }

    /**
     * What changed since the PR's previous review, at {@code to}. Empty on a first review.
     *
     * @throws IOException as {@link #previous(PrNumber)}
     */
    public Optional<SinceLastReview> since(PrNumber pr, CommitSha to, CommitSha toBase) throws IOException {
        Optional<Previous> previous = previous(pr);
        return previous.isEmpty() ? Optional.empty() : Optional.of(between(pr, previous.get(), to, toBase));
    }

    /** What changed between {@code previous} and {@code to}, whose merge-base is {@code toBase}. */
    public SinceLastReview between(PrNumber pr, Previous previous, CommitSha to, CommitSha toBase) {
        CommitSha from = previous.head();
        Optional<RebaseRecord> rebase = ports.verdicts().forPair(pr, from, to);

        Optional<CommitLog.Listing> listing =
                ports.commits().between(to, List.of(from, toBase), SinceLastReview.COMMIT_LIMIT);
        List<SinceLastReview.Commit> commits =
                listing.map(l -> l.commits().reversed()).orElse(List.of());
        Listed commitsListed = listing.isEmpty() ? Listed.UNREAD : listing.get().more() ? Listed.CUT : Listed.COMPLETE;

        Interdiff.Files files = interdiff.between(from, previous.base(), to, toBase, SinceLastReview.FILE_LIMIT);

        return new SinceLastReview(
                from,
                previous.base(),
                to,
                toBase,
                rebase,
                commits,
                commitsListed,
                files.files(),
                files.listed(),
                findings(pr, new Heads(to, toBase)));
    }

    /** The findings in the review file, by file id, each with its primary anchor's state at {@code to}. */
    private List<PriorFinding> findings(PrNumber pr, Heads to) {
        List<FindingView> prior = ports.findings().apply(pr).stream()
                .filter(f -> f.fileId().isPresent())
                .sorted(Comparator.comparing((FindingView f) -> f.fileId().orElseThrow())
                        .thenComparing(f -> f.key().value()))
                .toList();
        Map<FindingKey, List<Anchor>> primaries = new LinkedHashMap<>();
        for (FindingView f : prior) {
            primary(f).ifPresent(a -> primaries.put(f.key(), List.of(a)));
        }
        Map<FindingKey, List<RemappedAnchor>> remapped;
        try {
            remapped = primaries.isEmpty() ? Map.of() : ports.anchors().remapAll(primaries, to);
        } catch (RuntimeException e) {
            remapped = Map.of();
        }
        List<PriorFinding> out = new ArrayList<>();
        Map<String, Boolean> diffable = new HashMap<>();
        for (FindingView f : prior) {
            List<Anchor> anchors = primaries.getOrDefault(f.key(), List.of());
            AnchorState state = anchors.isEmpty()
                    ? AnchorState.NO_ANCHOR
                    : state(anchors.getFirst(), remapped.getOrDefault(f.key(), List.of()), to, diffable);
            out.add(new PriorFinding(f.key(), f.fileId(), f.severity(), f.title(), f.status(), state));
        }
        return out;
    }

    /** The finding's primary anchor, else its first. */
    private static Optional<Anchor> primary(FindingView finding) {
        return finding.anchors().stream()
                .filter(a -> a.role() == AnchorRole.PRIMARY)
                .findFirst()
                .or(() -> finding.anchors().stream().findFirst());
    }

    private AnchorState state(Anchor anchor, List<RemappedAnchor> remapped, Heads to, Map<String, Boolean> diffable) {
        if (remapped.isEmpty()) {
            return AnchorState.LOST;
        }
        return switch (remapped.getFirst().status()) {
            case MAPPED -> AnchorState.UNCHANGED;
            case MOVED -> AnchorState.MOVED;
            case LOST ->
                stillThere(anchor, to) && mappingRan(anchor, to, diffable)
                        ? AnchorState.CODE_CHANGED
                        : AnchorState.LOST;
        };
    }

    private static CommitSha target(Anchor anchor, Heads to) {
        return anchor.side() == Side.BASE ? to.mergeBase() : to.head();
    }

    /** Whether the anchored file is still at the commit its side maps to. */
    private boolean stillThere(Anchor anchor, Heads to) {
        return present(target(anchor, to), anchor);
    }

    private boolean present(CommitSha commit, Anchor anchor) {
        try {
            return ports.git().blobSize(commit, anchor.path()).isPresent();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Whether a lost anchor was lost because its lines changed, rather than because git could not map them (UX2-4).
     * The remap answers {@code LOST} for both: an unknown commit, a diff that timed out or is over the cap. So the
     * anchored file must be at the anchor's own commit and git must diff that commit against the target, once per
     * pair.
     */
    private boolean mappingRan(Anchor anchor, Heads to, Map<String, Boolean> diffable) {
        CommitSha target = target(anchor, to);
        if (anchor.commit().equals(target)) {
            return true;
        }
        if (!present(anchor.commit(), anchor)) {
            return false;
        }
        return diffable.computeIfAbsent(anchor.commit().hex() + ".." + target.hex(), unused -> {
            try {
                ports.diffs().diff(anchor.commit(), target);
                return true;
            } catch (RuntimeException e) {
                return false;
            }
        });
    }

    private static Optional<CommitSha> sha(String cell) {
        String value = cell.replace("`", "").strip().toLowerCase(Locale.ROOT);
        return SHA40.matcher(value).matches() ? Optional.of(CommitSha.of(value)) : Optional.empty();
    }
}
