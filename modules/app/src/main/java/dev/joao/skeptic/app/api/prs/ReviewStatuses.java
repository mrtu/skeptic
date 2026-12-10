package dev.joao.skeptic.app.api.prs;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.findings.WorkspaceReviewFiles;
import dev.joao.skeptic.app.api.prs.ReviewHistory.ReviewRunJson;
import dev.joao.skeptic.app.api.prs.ReviewHistory.VerdictJson;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Where each PR's review stands (UX §3.2): its freshness, whether a review runs, the verdict and the review history.
 * The reviewed head and the verdict come from the PR's review file, the rebase verdict from {@link RebaseVerdicts}
 * (UX-1), taken when there is one, so without it every moved head is {@code unknown}. Review file text is untrusted and
 * passes through as data.
 */
@Component
public class ReviewStatuses {

    /** Jobs whose queued or running state is a review in progress. */
    static final Set<JobType> RUNNING_TYPES = Set.of(JobType.REVIEW, JobType.CARRY_FORWARD);

    /** Parsed review files kept, by content hash. A few hundred PRs are reviewed at most. */
    static final int CACHE_SIZE = 512;

    private final Function<PrNumber, Optional<WorkspaceReviewFiles.Read>> files;
    private final Supplier<Optional<RebaseVerdicts>> verdicts;
    private final Map<String, FileFacts> parsed = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, FileFacts> eldest) {
            return size() > CACHE_SIZE;
        }
    };

    @Autowired
    public ReviewStatuses(WorkspaceReviewFiles files, ObjectProvider<RebaseVerdicts> verdicts) {
        this(files::find, provided(verdicts));
    }

    /** The rebase verdicts bean when there is one, asked on each use, so a bean that comes later is seen. */
    static Supplier<Optional<RebaseVerdicts>> provided(ObjectProvider<RebaseVerdicts> verdicts) {
        return () -> Optional.ofNullable(verdicts.getIfAvailable());
    }

    ReviewStatuses(
            Function<PrNumber, Optional<WorkspaceReviewFiles.Read>> files,
            Supplier<Optional<RebaseVerdicts>> verdicts) {
        this.files = files;
        this.verdicts = verdicts;
    }

    /** No review files and no rebase verdicts: every PR is {@code none}, with its jobs as its history. */
    static ReviewStatuses withoutFiles() {
        return new ReviewStatuses(pr -> Optional.empty(), Optional::empty);
    }

    /** The contract's {@code ReviewStatus}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record ReviewStatusJson(
            String freshness,
            boolean running,
            Optional<String> reviewedHead,
            Optional<VerdictJson> verdict,
            int runs,
            Optional<ReviewRunJson> lastRun,
            Optional<RebaseCheckJson> rebase,
            String next) {}

    /** The contract's {@code RebaseCheck}. */
    public record RebaseCheckJson(String from, String to, String result, Instant recordedAt) {}

    /**
     * What the review file says, once parsed: a review exists, its reviewed head when the metadata holds a full sha,
     * the metadata's verdict and the Review log, newest first.
     */
    record FileFacts(Optional<CommitSha> reviewedHead, Optional<String> verdict, List<LogEntry> log) {
        static final FileFacts UNPARSED = new FileFacts(Optional.empty(), Optional.empty(), List.of());

        static FileFacts of(ReviewFileView view) {
            Optional<Metadata> metadata = view.metadata();
            return new FileFacts(
                    metadata.flatMap(m -> sha(m.reviewedAtHead())),
                    metadata.flatMap(Metadata::verdict),
                    view.logEntries());
        }
    }

    /**
     * The PR's status for the queue and the PR page. A review file that can't be read (several for one PR, a link,
     * too large) still counts as a review, whose head is unknown: the list never fails for one PR's file.
     *
     * @param latest the latest synced snapshot
     * @param jobs the PR's jobs, any type and order
     */
    public ReviewStatusJson status(PrSnapshot latest, List<Job> jobs) {
        Optional<FileFacts> file;
        try {
            file = facts(latest.pr());
        } catch (RuntimeException unreadable) {
            file = Optional.of(FileFacts.UNPARSED);
        }
        List<ReviewRunJson> history =
                ReviewHistory.rows(jobs, file.map(FileFacts::log).orElse(List.of()));
        Optional<Job> running = jobs.stream()
                .filter(ReviewStatuses::isRunning)
                .max(Comparator.comparing(Job::created).thenComparing(j -> j.id().value()));
        Optional<CommitSha> reviewedHead = file.flatMap(FileFacts::reviewedHead);
        CommitSha head = latest.head();
        Optional<RebaseRecord> rebase = reviewedHead
                .filter(reviewed -> !reviewed.equals(head))
                .flatMap(reviewed -> verdicts.get()
                        .flatMap(v -> v.forHead(latest.pr(), head))
                        .filter(r -> r.from().equals(reviewed) && r.to().equals(head)));
        String freshness = freshness(file.isPresent(), reviewedHead, head, rebase);
        Optional<ReviewRunJson> lastRun = running.isPresent()
                ? history.stream()
                        .filter(r ->
                                r.job().equals(Optional.of(running.get().id().value())))
                        .findFirst()
                : history.stream().findFirst();
        return new ReviewStatusJson(
                freshness,
                running.isPresent(),
                reviewedHead.map(CommitSha::hex),
                file.flatMap(FileFacts::verdict).flatMap(ReviewHistory::verdict),
                history.size(),
                lastRun,
                rebase.map(r -> new RebaseCheckJson(
                        r.from().hex(), r.to().hex(), r.result().name(), r.recordedAt())),
                next(freshness, running.isPresent()));
    }

    /**
     * The PR's review history, newest first. Unlike {@link #status}, a review file that can't be read is the problem
     * the reviews directory has (a 409), so the history never silently drops the file's runs.
     */
    public List<ReviewRunJson> history(PrNumber pr, List<Job> jobs) {
        return ReviewHistory.rows(jobs, facts(pr).map(FileFacts::log).orElse(List.of()));
    }

    /**
     * UX §3.2: {@code none} with no review, {@code current} when the reviewed head is the latest synced head, else the
     * rebase verdict recorded for that pair (rebased or stale), and {@code unknown} without one, with an
     * UNREACHABLE one, or when the review's head is not known. {@code rebase} must already be the verdict for this
     * pair: one for another reviewed head is no verdict.
     */
    static String freshness(
            boolean reviewed, Optional<CommitSha> reviewedHead, CommitSha head, Optional<RebaseRecord> rebase) {
        if (!reviewed) {
            return "none";
        }
        if (reviewedHead.isEmpty()) {
            return "unknown";
        }
        if (reviewedHead.get().equals(head)) {
            return "current";
        }
        return rebase.map(r -> switch (r.result()) {
                    case REBASE_ONLY -> "rebased";
                    case SUBSTANTIVE -> "stale";
                    case UNREACHABLE -> "unknown";
                })
                .orElse("unknown");
    }

    /** The primary action for a freshness: VIEW while a review runs. */
    static String next(String freshness, boolean running) {
        if (running) {
            return "VIEW";
        }
        return switch (freshness) {
            case "none" -> "REVIEW";
            case "current" -> "NONE";
            case "rebased" -> "CARRY_FORWARD";
            case "stale" -> "RE_REVIEW";
            default -> "SYNC";
        };
    }

    /** The PR's review file, parsed once per content. Empty when the PR has none. */
    private Optional<FileFacts> facts(PrNumber pr) {
        Optional<WorkspaceReviewFiles.Read> read = files.apply(pr);
        if (read.isEmpty()) {
            return Optional.empty();
        }
        String key = sha256(read.get().bytes());
        synchronized (parsed) {
            FileFacts cached = parsed.get(key);
            if (cached != null) {
                return Optional.of(cached);
            }
        }
        FileFacts facts =
                WorkspaceReviewFiles.view(read.get()).map(FileFacts::of).orElse(FileFacts.UNPARSED);
        synchronized (parsed) {
            parsed.put(key, facts);
        }
        return Optional.of(facts);
    }

    /** A full sha from the metadata, with or without its backticks. */
    static Optional<CommitSha> sha(String text) {
        return PrHeads.sha(text.replace("`", "").strip().toLowerCase(Locale.ROOT));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Whether a job is a review run that is queued or running. */
    static boolean isRunning(Job job) {
        return RUNNING_TYPES.contains(job.type())
                && (job.status() == JobStatus.QUEUED || job.status() == JobStatus.RUNNING);
    }
}
