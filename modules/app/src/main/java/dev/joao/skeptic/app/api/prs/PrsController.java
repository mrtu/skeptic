package dev.joao.skeptic.app.api.prs;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Snapshotted PRs ({@code /api/prs}, {@code /api/prs/{n}}). PR text (title, body, author) is untrusted and only ever
 * leaves as JSON strings.
 */
@RestController
@RequestMapping(path = "/api/prs", produces = MediaType.APPLICATION_JSON_VALUE)
public class PrsController {

    private static final Set<String> FILTERS = Set.of("review-requested", "all");
    private static final Set<String> STATES = Set.of("OPEN", "CLOSED", "MERGED");

    /** How many of a PR's latest jobs are searched for its last promoted review. */
    static final int REVIEW_SEARCH = 100;

    private final PrSnapshots snapshots;
    private final JobQueue queue;
    private final ObjectProvider<ReviewRuns> reviewRuns;
    private final PrHeads heads;

    public PrsController(PrSnapshots snapshots, JobQueue queue, ObjectProvider<ReviewRuns> reviewRuns, PrHeads heads) {
        this.snapshots = snapshots;
        this.queue = queue;
        this.reviewRuns = reviewRuns;
        this.heads = heads;
    }

    /** The contract's {@code PrSummary}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record PrSummary(
            int number,
            String title,
            String author,
            String url,
            String state,
            String head,
            String reviewState,
            Instant updatedAt) {}

    /** The contract's {@code PrHead}. */
    public record PrHead(String head, String mergeBase, Instant syncedAt) {}

    /** The contract's {@code PrDetail}: a {@code PrSummary} and the snapshot of the latest synced head. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record PrDetail(
            int number,
            String title,
            String author,
            String url,
            String state,
            String head,
            String reviewState,
            Instant updatedAt,
            String baseRef,
            String mergeBase,
            String baseTip,
            List<PrHead> heads,
            List<Integer> stackParents,
            List<String> linearIds,
            Optional<String> reviewFilePath,
            String body) {}

    /**
     * Every snapshotted PR, newest activity first. Until the poller (a later WP) records review requests, both
     * filters return every snapshotted PR.
     */
    @GetMapping
    public List<PrSummary> list(@RequestParam(defaultValue = "review-requested") String filter) {
        if (!FILTERS.contains(filter)) {
            throw ApiProblems.badRequest("filter must be one of review-requested, all");
        }
        return snapshots.list().stream()
                .flatMap(pr -> snapshots.latest(pr).stream())
                .map(this::summary)
                .sorted(Comparator.comparing(PrSummary::updatedAt)
                        .reversed()
                        .thenComparing(PrSummary::number, Comparator.reverseOrder()))
                .toList();
    }

    @GetMapping("/{n}")
    public PrDetail get(@PathVariable("n") String n) {
        PrNumber pr = PrHeads.number(n).orElseThrow(() -> ApiProblems.notFound("No PR " + n));
        PrSnapshot latest = snapshots.latest(pr).orElseThrow(() -> ApiProblems.notFound("PR " + n + " is not synced"));
        PrSummary summary = summary(latest);
        return new PrDetail(
                summary.number(),
                summary.title(),
                summary.author(),
                summary.url(),
                summary.state(),
                summary.head(),
                summary.reviewState(),
                summary.updatedAt(),
                latest.baseRef(),
                latest.mergeBase().hex(),
                latest.baseTip().hex(),
                snapshots.history(pr).stream()
                        .map(s -> new PrHead(s.head().hex(), s.mergeBase().hex(), s.syncedAt()))
                        .toList(),
                latest.context().stackParents().stream().map(PrNumber::value).toList(),
                latest.context().linearIds(),
                reviewFilePath(pr),
                latest.context().body());
    }

    /** The contract's {@code ReviewThread}. Comment text is untrusted and leaves only as JSON strings. */
    public record ThreadJson(String id, String path, int line, boolean resolved, List<CommentJson> comments) {}

    /** One comment of a {@link ThreadJson}. */
    public record CommentJson(String author, String body, Instant createdAt) {}

    /**
     * The review threads of the sync snapshot at {@code head} (the latest by default). A thread on the whole PR, or
     * one GitHub no longer places on a line, has no place in the diff and is left out.
     */
    @GetMapping("/{n}/threads")
    public List<ThreadJson> threads(@PathVariable("n") String n, @RequestParam("head") Optional<String> head) {
        PrSnapshot snapshot = heads.snapshot(n, head);
        return snapshot.context().threads().stream()
                .filter(t -> t.path().isPresent()
                        && t.line().filter(line -> line >= 1).isPresent())
                .map(t -> new ThreadJson(
                        t.id(),
                        t.path().orElseThrow().value(),
                        t.line().orElseThrow(),
                        t.resolved(),
                        t.comments().stream()
                                .map(c -> new CommentJson(c.author(), c.body(), c.createdAt()))
                                .toList()))
                .toList();
    }

    /** Where the PR's newest succeeded review promoted its file (DESIGN §5.4, the path {@code skeptic review} prints). */
    Optional<String> reviewFilePath(PrNumber pr) {
        ReviewRuns runs = reviewRuns.getIfAvailable();
        if (runs == null) {
            return Optional.empty();
        }
        return queue
                .latest(new JobFilter(OptionalInt.of(pr.value()), Optional.of(JobStatus.SUCCEEDED)), REVIEW_SEARCH)
                .stream()
                .filter(job -> job.type() == JobType.REVIEW)
                .flatMap(job -> runs.find(job.id()).flatMap(ReviewRuns.ReviewRun::promotedPath).stream())
                .map(path -> path.toAbsolutePath().toString())
                .findFirst();
    }

    private PrSummary summary(PrSnapshot latest) {
        Optional<Job> lastJob =
                queue.latest(JobFilter.forPr(latest.pr().value()), 1).stream().findFirst();
        Instant updatedAt = lastJob.map(PrsController::lastActivity)
                .filter(t -> t.isAfter(latest.syncedAt()))
                .orElse(latest.syncedAt());
        return new PrSummary(
                latest.pr().value(),
                latest.title(),
                latest.author(),
                latest.url(),
                state(latest.context().state()),
                latest.head().hex(),
                reviewState(lastJob),
                updatedAt);
    }

    private static Instant lastActivity(Job job) {
        return job.finished().or(job::started).orElse(job.created());
    }

    /**
     * The latest job's status. Promoted reviews (FIN-3, WF-2) will add {@code reviewed} and {@code behind}; until
     * then a PR with no running or stuck job is {@code none}.
     */
    static String reviewState(Optional<Job> lastJob) {
        return lastJob.map(Job::status)
                .map(status -> switch (status) {
                    case QUEUED, RUNNING -> "running";
                    case NEEDS_ATTENTION -> "needs-attention";
                    default -> "none";
                })
                .orElse("none");
    }

    /** {@code gh} reports OPEN, CLOSED or MERGED. Anything else (an empty state) is a PR synced as open. */
    static String state(String state) {
        String upper = state.toUpperCase(Locale.ROOT);
        return STATES.contains(upper) ? upper : "OPEN";
    }
}
