package dev.joao.skeptic.app.api.prs;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.workflows.since.SinceLastReview;
import dev.joao.skeptic.workflows.since.SinceLastReviews;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/prs/{n}/since?from=} (UX §3.4): what changed between the previous review's head and the PR's latest
 * synced head, the facts a re-review's addendum gets. Commit subjects and authors and finding titles are untrusted and
 * leave only as JSON strings.
 *
 * <p>{@code from} defaults to the head the PR's review file was reviewed at, with its base. Another {@code from} must
 * be that head or a commit one of the PR's synced snapshots pinned (head, merge-base or base tip), so git only ever
 * reads commits sync fetched. 404 when the PR was never synced, has no previous review and no {@code from}, or the
 * {@code from} is not pinned. 400 for a {@code from} that is not a full commit id.
 *
 * <p>{@code commitsListed} and {@code filesListed} say for each list whether it is whole, cut at its limit, or not read
 * because git could not list it (UX2-3): an empty list that was not read does not mean none.
 */
@RestController
@RequestMapping(path = "/api/prs", produces = MediaType.APPLICATION_JSON_VALUE)
public class SinceController {

    private final PrSnapshots snapshots;
    private final SinceLastReviews since;

    public SinceController(PrSnapshots snapshots, SinceLastReviews since) {
        this.snapshots = snapshots;
        this.since = since;
    }

    /** The contract's {@code SinceLastReview}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record SinceJson(
            String from,
            String to,
            Optional<RebaseJson> rebase,
            List<CommitJson> commits,
            boolean truncated,
            String commitsListed,
            String filesListed,
            List<FileJson> files,
            List<FindingJson> findings) {}

    /** The contract's {@code RebaseCheck}. */
    public record RebaseJson(String from, String to, String result, Instant recordedAt) {}

    /** A commit of {@link SinceJson}. */
    public record CommitJson(String sha, String subject, String author, Instant committedAt) {}

    /** A file of {@link SinceJson}. */
    public record FileJson(String path, String change, int additions, int deletions) {}

    /** A prior finding of {@link SinceJson}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record FindingJson(
            String key, Optional<String> fileId, String severity, String title, String status, String anchorState) {}

    @GetMapping("/{n}/since")
    public SinceJson since(@PathVariable("n") String n, @RequestParam("from") Optional<String> from) {
        PrNumber pr = PrHeads.number(n).orElseThrow(() -> ApiProblems.notFound("No PR " + n));
        Optional<CommitSha> asked = from.map(f ->
                PrHeads.sha(f).orElseThrow(() -> ApiProblems.badRequest("from must be a full lowercase commit id")));
        PrSnapshot latest = snapshots.latest(pr).orElseThrow(() -> ApiProblems.notFound("PR " + n + " is not synced"));
        Optional<SinceLastReviews.Previous> reviewed;
        try {
            reviewed = since.previous(pr);
        } catch (IOException e) {
            throw ApiProblems.notFound("The previous review of PR " + n + " can't be read: " + e.getMessage());
        }
        SinceLastReviews.Previous previous;
        if (asked.isEmpty()) {
            previous = reviewed.orElseThrow(() -> ApiProblems.notFound(
                    "PR " + n + " has no previous review: no review file names a Reviewed at head"));
        } else if (reviewed.isPresent() && reviewed.get().head().equals(asked.get())) {
            previous = reviewed.get();
        } else {
            CommitSha head = asked.get();
            if (!pinnedBy(pr, head)) {
                throw ApiProblems.notFound("Not a commit a synced head of PR " + n + " pinned: " + head.hex());
            }
            previous =
                    new SinceLastReviews.Previous(head, snapshots.at(pr, head).map(PrSnapshot::mergeBase));
        }
        return json(since.between(pr, previous, latest.head(), latest.mergeBase()));
    }

    /** Whether one of the PR's synced snapshots pinned the commit, as its head, merge-base or base tip. */
    private boolean pinnedBy(PrNumber pr, CommitSha commit) {
        return snapshots.history(pr).stream()
                .anyMatch(s -> s.head().equals(commit)
                        || s.mergeBase().equals(commit)
                        || s.baseTip().equals(commit));
    }

    static SinceJson json(SinceLastReview since) {
        return new SinceJson(
                since.from().hex(),
                since.to().hex(),
                since.rebase().map(SinceController::rebase),
                since.commits().stream()
                        .map(c -> new CommitJson(c.sha().hex(), c.subject(), c.author(), c.committedAt()))
                        .toList(),
                since.truncated(),
                since.commitsListed().name(),
                since.filesListed().name(),
                since.files().stream()
                        .map(f -> new FileJson(f.path().value(), f.change().name(), f.additions(), f.deletions()))
                        .toList(),
                since.findings().stream()
                        .map(f -> new FindingJson(
                                f.key().value(),
                                f.fileId().map(Object::toString),
                                f.severity().name(),
                                f.title(),
                                f.status().name(),
                                f.anchorState().name()))
                        .toList());
    }

    private static RebaseJson rebase(RebaseRecord record) {
        return new RebaseJson(
                record.from().hex(), record.to().hex(), record.result().name(), record.recordedAt());
    }
}
