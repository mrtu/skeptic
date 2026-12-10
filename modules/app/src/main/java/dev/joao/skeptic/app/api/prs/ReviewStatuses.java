package dev.joao.skeptic.app.api.prs;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.findings.ReviewFileLint;
import dev.joao.skeptic.app.api.findings.WorkspaceReviewFiles;
import dev.joao.skeptic.app.api.prs.ReviewHistory.Heading;
import dev.joao.skeptic.app.api.prs.ReviewHistory.Recorded;
import dev.joao.skeptic.app.api.prs.ReviewHistory.ReviewRunJson;
import dev.joao.skeptic.app.api.prs.ReviewHistory.VerdictJson;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.MetadataBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.workflows.review.ResumableReviews;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Where each PR's review stands (UX §3.2): its freshness, whether a review runs, the verdict, the review history and
 * the next action. The reviewed head and the verdict come from the PR's review file, the rebase verdict from
 * {@link RebaseVerdicts} (UX-1), taken when there is one, so without it every moved head is {@code unknown}. Review
 * file text is untrusted and passes through as data.
 *
 * <p>The next action never leads to a refusal (wave UXa review, UX3-2, UX3-3): a review that can still resume, or a
 * review file the linter fails (as last checked: the status never runs the linter itself), makes it {@code VIEW} with
 * {@code resumeJob} or {@code failsLint} saying why, and a review whose head no sync can find ({@code Reviewed at head}
 * not a full sha, or the rebase check {@code UNREACHABLE}) makes it {@code RE_REVIEW}, not a {@code SYNC} that changes
 * nothing.
 */
@Component
public class ReviewStatuses {

    /** Jobs whose queued or running state is a review in progress. */
    static final Set<JobType> RUNNING_TYPES = Set.of(JobType.REVIEW, JobType.CARRY_FORWARD);

    /** Review jobs that stopped and may still be resumed. */
    static final Set<JobStatus> STOPPED = Set.of(JobStatus.BUDGET_EXCEEDED, JobStatus.INTERRUPTED);

    /** Parsed review files kept, by content hash. A few hundred PRs are reviewed at most. */
    static final int CACHE_SIZE = 1_024;

    /** The job events the history reads: the entries a run wrote, a review's promotion and its export first. */
    static final Set<String> RUN_EVENTS = Set.of(ReviewHistory.LOG_ENTRY_EVENT, "review-file", "export-outcome");

    /** What the status reads besides the review file and the rebase verdicts, each of which may be missing. */
    record Sources(
            Function<List<Job>, Map<JobId, List<JobEvent>>> events,
            Function<JobId, Optional<String>> reviewedHead,
            Function<PrNumber, Optional<JobId>> resumable,
            BiFunction<PrNumber, WorkspaceReviewFiles.Read, Optional<Boolean>> failsLint) {

        static final Sources NONE = new Sources(
                jobs -> Map.of(), job -> Optional.empty(), pr -> Optional.empty(), (pr, file) -> Optional.empty());
    }

    private final Supplier<Function<PrNumber, Optional<WorkspaceReviewFiles.Read>>> files;
    private final Supplier<Optional<RebaseVerdicts>> verdicts;
    private final Sources sources;
    private final Map<String, FileFacts> parsed = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, FileFacts> eldest) {
            return size() > CACHE_SIZE;
        }
    };

    @Autowired
    public ReviewStatuses(
            WorkspaceReviewFiles files,
            ObjectProvider<RebaseVerdicts> verdicts,
            ObjectProvider<JobEventStream> events,
            ObjectProvider<ReviewRuns> runs,
            ObjectProvider<ResumableReviews> resumable,
            ObjectProvider<ReviewFileLint> lint) {
        this(
                files::listing,
                provided(verdicts),
                new Sources(
                        jobs -> Optional.ofNullable(events.getIfAvailable())
                                .map(e -> e.ofTypes(jobs.stream().map(Job::id).toList(), RUN_EVENTS))
                                .orElse(Map.of()),
                        job -> Optional.ofNullable(runs.getIfAvailable())
                                .flatMap(r -> r.find(job))
                                .map(run -> run.head().hex()),
                        pr -> Optional.ofNullable(resumable.getIfAvailable())
                                .flatMap(r -> r.of(pr))
                                .map(ResumableReviews.Resumable::job),
                        (pr, file) -> Optional.ofNullable(lint.getIfAvailable())
                                .flatMap(l -> l.cached(pr, file.bytes()))
                                .map(result -> result.status() == ReviewFileLint.Status.FAILED)));
    }

    /** The rebase verdicts bean when there is one, asked on each use, so a bean that comes later is seen. */
    static Supplier<Optional<RebaseVerdicts>> provided(ObjectProvider<RebaseVerdicts> verdicts) {
        return () -> Optional.ofNullable(verdicts.getIfAvailable());
    }

    ReviewStatuses(
            Function<PrNumber, Optional<WorkspaceReviewFiles.Read>> files,
            Supplier<Optional<RebaseVerdicts>> verdicts) {
        this(() -> files, verdicts, Sources.NONE);
    }

    ReviewStatuses(
            Function<PrNumber, Optional<WorkspaceReviewFiles.Read>> files,
            Supplier<Optional<RebaseVerdicts>> verdicts,
            Sources sources) {
        this(() -> files, verdicts, sources);
    }

    /**
     * @param files gives a reader of review files, asked once per request, so a list reads the reviews directory once
     */
    ReviewStatuses(
            Supplier<Function<PrNumber, Optional<WorkspaceReviewFiles.Read>>> files,
            Supplier<Optional<RebaseVerdicts>> verdicts,
            Sources sources) {
        this.files = files;
        this.verdicts = verdicts;
        this.sources = sources;
    }

    /** No review files and no rebase verdicts: every PR is {@code none}, with its jobs as its history. */
    static ReviewStatuses withoutFiles() {
        return new ReviewStatuses(pr -> Optional.empty(), Optional::empty);
    }

    /**
     * The contract's {@code ReviewStatus}.
     *
     * @param resumeJob a review of the PR that stopped and can still be resumed: resume or dismiss it before anything
     *     else, as a new review would discard its drafts and an export or a carry forward is refused meanwhile
     * @param failsLint present and true when the review file failed the linter when last checked, so it can't be
     *     carried forward until it is fixed
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record ReviewStatusJson(
            String freshness,
            boolean running,
            Optional<String> reviewedHead,
            Optional<VerdictJson> verdict,
            int runs,
            Optional<ReviewRunJson> lastRun,
            Optional<RebaseCheckJson> rebase,
            String next,
            Optional<String> resumeJob,
            Optional<Boolean> failsLint) {}

    /** The contract's {@code RebaseCheck}. */
    public record RebaseCheckJson(String from, String to, String result, Instant recordedAt) {}

    /**
     * What the review file says, once parsed: a review exists, its reviewed head when the metadata holds a full sha,
     * the verdict and the Review log, newest first. The verdict is the metadata's {@code Verdict} row whatever the
     * other rows hold: a short or missing {@code Reviewed at head} loses the head, never the verdict (UX3-2).
     */
    record FileFacts(Optional<CommitSha> reviewedHead, Optional<String> verdict, List<LogEntry> log) {
        static final FileFacts UNPARSED = new FileFacts(Optional.empty(), Optional.empty(), List.of());

        static FileFacts of(ReviewFileView view) {
            return of(view, Optional.empty());
        }

        static FileFacts of(ReviewFile file) {
            Optional<String> row = file.blocks().stream()
                    .filter(b -> b instanceof MetadataBlock)
                    .map(b -> (MetadataBlock) b)
                    .findFirst()
                    .flatMap(ReviewStatuses::verdictRow);
            return of(file.buildView(), row);
        }

        private static FileFacts of(ReviewFileView view, Optional<String> verdictRow) {
            Optional<Metadata> metadata = view.metadata();
            return new FileFacts(
                    metadata.flatMap(m -> sha(m.reviewedAtHead())),
                    metadata.flatMap(Metadata::verdict).or(() -> verdictRow),
                    view.logEntries());
        }
    }

    /** The {@code Verdict} row of the metadata table, its key matched ignoring case, when it is not blank. */
    private static Optional<String> verdictRow(MetadataBlock block) {
        return block.rows().entrySet().stream()
                .filter(e -> e.getKey().strip().equalsIgnoreCase("verdict"))
                .map(Map.Entry::getValue)
                .filter(v -> !v.isBlank())
                .findFirst();
    }

    /**
     * The PR's status for the queue and the PR page. A review file that can't be read (several for one PR, a link,
     * too large) still counts as a review, whose head is unknown: the list never fails for one PR's file.
     *
     * @param latest the latest synced snapshot
     * @param jobs the PR's jobs, any type and order
     */
    public ReviewStatusJson status(PrSnapshot latest, List<Job> jobs) {
        return forRequest(jobs).status(latest, jobs);
    }

    /**
     * The statuses of one request: the reviews directory is listed once and the run events of {@code jobs} are read
     * in one go, however many PRs it then answers for (UX3-6).
     *
     * @param jobs every job the request will ask about
     */
    public Request forRequest(List<Job> jobs) {
        List<Job> runs = jobs.stream()
                .filter(j -> ReviewHistory.RUN_TYPES.contains(j.type()))
                .toList();
        return new Request(
                files.get(), runs.isEmpty() ? Map.of() : sources.events().apply(runs));
    }

    /** One request's statuses, see {@link #forRequest}. */
    public final class Request {
        private final Function<PrNumber, Optional<WorkspaceReviewFiles.Read>> reader;
        private final Map<JobId, List<JobEvent>> events;

        private Request(
                Function<PrNumber, Optional<WorkspaceReviewFiles.Read>> reader, Map<JobId, List<JobEvent>> events) {
            this.reader = reader;
            this.events = events;
        }

        /** As {@link ReviewStatuses#status}. */
        public ReviewStatusJson status(PrSnapshot latest, List<Job> jobs) {
            Optional<WorkspaceReviewFiles.Read> read;
            Optional<FileFacts> file;
            try {
                read = reader.apply(latest.pr());
                file = read.map(ReviewStatuses.this::facts);
            } catch (RuntimeException unreadable) {
                read = Optional.empty();
                file = Optional.of(FileFacts.UNPARSED);
            }
            List<ReviewRunJson> history =
                    ReviewHistory.rows(jobs, file.map(FileFacts::log).orElse(List.of()), this::recorded);
            Optional<Job> running = jobs.stream()
                    .filter(ReviewStatuses::isRunning)
                    .max(Comparator.comparing(Job::created).thenComparing(j -> j.id().value()));
            Optional<CommitSha> reviewedHead = file.flatMap(FileFacts::reviewedHead);
            CommitSha head = latest.head();
            Optional<RebaseRecord> rebase = reviewedHead
                    .filter(reviewed -> !reviewed.equals(head))
                    // By pair: a newer verdict for the head against another old head never hides this one (UXC-1)
                    .flatMap(reviewed -> verdicts.get()
                            .flatMap(v -> v.forPair(latest.pr(), reviewed, head))
                            .filter(r -> r.from().equals(reviewed) && r.to().equals(head)));
            String freshness = freshness(file.isPresent(), reviewedHead, head, rebase);
            Optional<JobId> resumable = running.isPresent() ? Optional.empty() : resumable(latest.pr(), jobs);
            boolean failsLint = freshness.equals("rebased")
                    && read.flatMap(r -> sources.failsLint().apply(latest.pr(), r))
                            .orElse(false);
            boolean noSyncHelps = file.isPresent()
                    && (reviewedHead.isEmpty()
                            || rebase.map(r -> r.result() == RebaseResult.UNREACHABLE)
                                    .orElse(false));
            Optional<ReviewRunJson> lastRun = running.isPresent()
                    ? history.stream()
                            .filter(r -> r.job()
                                    .equals(Optional.of(running.get().id().value())))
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
                    next(freshness, running.isPresent(), noSyncHelps, resumable.isPresent(), failsLint),
                    resumable.map(JobId::value),
                    failsLint ? Optional.of(true) : Optional.empty());
        }

        /** The PR's review history, as {@link ReviewStatuses#history}. */
        List<ReviewRunJson> history(PrNumber pr, List<Job> jobs) {
            return ReviewHistory.rows(
                    jobs,
                    reader.apply(pr)
                            .map(ReviewStatuses.this::facts)
                            .map(FileFacts::log)
                            .orElse(List.of()),
                    this::recorded);
        }

        /** What the job's events and run say of it. */
        private Recorded recorded(Job job) {
            List<JobEvent> mine = events.getOrDefault(job.id(), List.of());
            boolean promoted = mine.stream().anyMatch(e -> e.type().equals("review-file"));
            boolean exportedFirst = job.type() == JobType.REVIEW
                    && mine.stream()
                            .anyMatch(e -> e.type().equals("export-outcome")
                                    && e.summary().startsWith("exported"));
            List<Heading> wrote = mine.stream()
                    .filter(e -> e.type().equals(ReviewHistory.LOG_ENTRY_EVENT))
                    .flatMap(e -> heading(e).stream())
                    .toList();
            Optional<String> head = job.type() == JobType.REVIEW
                            && job.headSha().filter(h -> !h.isBlank()).isEmpty()
                    ? sources.reviewedHead().apply(job.id())
                    : Optional.empty();
            return new Recorded(head, promoted, exportedFirst, wrote);
        }

        /**
         * The PR's newest review when it stopped and can still resume. Only a stopped newest review is asked about, so
         * the list asks for almost no PR.
         */
        private Optional<JobId> resumable(PrNumber pr, List<Job> jobs) {
            Optional<Job> newest = jobs.stream()
                    .filter(j -> j.type() == JobType.REVIEW)
                    .max(Comparator.comparing(Job::created).thenComparing(j -> j.id().value()));
            if (newest.isEmpty() || !STOPPED.contains(newest.get().status())) {
                return Optional.empty();
            }
            return sources.resumable().apply(pr);
        }
    }

    /**
     * The summary the workflows' handlers write for a {@link ReviewHistory#LOG_ENTRY_EVENT} (FIX-27): {@code <date>
     * <kind> @ <hex sha>, entry <position> of the log}. The kind is greedy, so the last {@code " @ "} splits it from the
     * sha whatever the kind holds.
     */
    private static final Pattern LOG_ENTRY_SUMMARY =
            Pattern.compile("(\\d{4}-\\d{2}-\\d{2}) (.{1,64}) @ ([0-9a-fA-F]{1,40}), entry (\\d{1,9}) of the log");

    /**
     * A heading from a {@link ReviewHistory#LOG_ENTRY_EVENT}: its summary as the handlers write it, or a detail with
     * {@code date}, {@code kind}, {@code sha} and {@code position}. Empty when it holds neither.
     */
    static Optional<Heading> heading(JobEvent event) {
        Matcher m = LOG_ENTRY_SUMMARY.matcher(event.summary());
        if (event.detail().isEmpty() && m.matches()) {
            try {
                int position = Integer.parseInt(m.group(4));
                return Optional.of(new Heading(
                        LocalDate.parse(m.group(1)),
                        m.group(2),
                        m.group(3),
                        position >= 1 ? Optional.of(position) : Optional.empty()));
            } catch (DateTimeParseException e) {
                return Optional.empty();
            }
        }
        Map<String, Object> detail = event.detail().orElse(Map.of());
        if (!(detail.get("date") instanceof String date)
                || !(detail.get("kind") instanceof String kind)
                || !(detail.get("sha") instanceof String sha)) {
            return Optional.empty();
        }
        Optional<Integer> position = detail.get("position") instanceof Long n && n >= 1 && n <= Integer.MAX_VALUE
                ? Optional.of(n.intValue())
                : Optional.empty();
        try {
            return Optional.of(new Heading(LocalDate.parse(date), kind, sha, position));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /**
     * The PR's review history, newest first. Unlike {@link #status}, a review file that can't be read is the problem
     * the reviews directory has (a 409), so the history never silently drops the file's runs.
     */
    public List<ReviewRunJson> history(PrNumber pr, List<Job> jobs) {
        return forRequest(jobs).history(pr, jobs);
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

    /** The primary action for a freshness, with nothing holding it back. */
    static String next(String freshness, boolean running) {
        return next(freshness, running, false, false, false);
    }

    /**
     * The primary action: VIEW while a review runs, or while a stopped review can resume (the job to resume or dismiss
     * comes beside it), or when a rebased review's file fails the linter, which a carry forward refuses. An
     * {@code unknown} freshness asks for a sync only while one can tell: a review whose head no sync can place asks
     * for a re-review.
     *
     * @param noSyncHelps the review's head is not a full sha, or the rebase check found it UNREACHABLE already
     */
    static String next(String freshness, boolean running, boolean noSyncHelps, boolean resumable, boolean failsLint) {
        if (running || resumable) {
            return "VIEW";
        }
        return switch (freshness) {
            case "none" -> "REVIEW";
            case "current" -> "NONE";
            case "rebased" -> failsLint ? "VIEW" : "CARRY_FORWARD";
            case "stale" -> "RE_REVIEW";
            default -> noSyncHelps ? "RE_REVIEW" : "SYNC";
        };
    }

    /** The review file, parsed once per content. */
    private FileFacts facts(WorkspaceReviewFiles.Read read) {
        String key = sha256(read.bytes());
        synchronized (parsed) {
            FileFacts cached = parsed.get(key);
            if (cached != null) {
                return cached;
            }
        }
        FileFacts facts = read.parse().file().map(FileFacts::of).orElse(FileFacts.UNPARSED);
        synchronized (parsed) {
            parsed.put(key, facts);
        }
        return facts;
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
