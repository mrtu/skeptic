package dev.joao.skeptic.workflows.cleanup;

import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.internal.review.ReviewFiles;
import dev.joao.skeptic.workflows.internal.review.ReviewRunRepository;
import dev.joao.skeptic.workflows.review.ReplaySource;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import dev.joao.skeptic.workflows.review.ReviewSources;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import javax.sql.DataSource;

/**
 * Deletes run directories ({@code <runBaseDir>/<job id>}, DESIGN §5.5) whose job ended more than
 * {@link #DEFAULT_EXPIRY} ago and that nothing still uses. A directory is kept when:
 *
 * <ul>
 *   <li>its name is not the id of a job the queue knows, or it is not a directory (a link is never followed);
 *   <li>its job is queued or running, or ended (else started, else was created) less than the expiry ago;
 *   <li>it is a review whose promoted file was not merged yet: the next start merges it;
 *   <li>it is a review whose head is still the commit of a finding anchor of its PR;
 *   <li>it is the sync whose recording a snapshot uses: the newest sync of the head of its PR's latest snapshot, or
 *       of the head of a review that is queued or running.
 * </ul>
 *
 * <p>Deleting the run of a review that ended budget-exceeded or interrupted also discards its live drafts, as it can
 * no longer be resumed.
 *
 * <p>Deleting removes the tree without following links. Safe to run while jobs run: it only deletes the directories
 * of jobs that ended. FIX-10 schedules it daily.
 */
public final class RunDirectoryCleanup {
    /** DESIGN §5.5: a run directory is kept until its job is finalised or 30 days have passed. */
    public static final Duration DEFAULT_EXPIRY = Duration.ofDays(30);

    private static final System.Logger log = System.getLogger(RunDirectoryCleanup.class.getName());
    private static final Set<JobStatus> LIVE = Set.of(JobStatus.QUEUED, JobStatus.RUNNING);
    private static final Set<JobStatus> RESUMABLE = Set.of(JobStatus.BUDGET_EXCEEDED, JobStatus.INTERRUPTED);

    /**
     * What the cleanup reads.
     *
     * @param runBaseDir where run directories live ({@code skeptic.runs-dir})
     * @param queue the job queue, supplied lazily as the queue is built after the handlers
     * @param snapshots the PR snapshots, for the recordings they use
     * @param findings the findings, for the commits their anchors use
     * @param dataSource {@code skeptic.db}, for the review runs
     * @param drafts the sink whose live drafts a review that can no longer be resumed leaves, when given
     */
    public record Ports(
            Path runBaseDir,
            Supplier<JobQueue> queue,
            PrSnapshots snapshots,
            FindingQuery findings,
            DataSource dataSource,
            Clock clock,
            Optional<SubmissionSink> drafts) {

        /** Ports without a sink: drafts are not discarded. */
        public Ports(
                Path runBaseDir,
                Supplier<JobQueue> queue,
                PrSnapshots snapshots,
                FindingQuery findings,
                DataSource dataSource,
                Clock clock) {
            this(runBaseDir, queue, snapshots, findings, dataSource, clock, Optional.empty());
        }
    }

    /** What one sweep did: the directories it deleted and the job directories it kept. */
    public record Swept(List<Path> deleted, List<Path> kept) {
        public Swept {
            deleted = List.copyOf(deleted);
            kept = List.copyOf(kept);
        }
    }

    private final Ports ports;
    private final Duration expiry;
    private final ReviewRunRepository runs;

    public RunDirectoryCleanup(Ports ports) {
        this(ports, DEFAULT_EXPIRY);
    }

    public RunDirectoryCleanup(Ports ports, Duration expiry) {
        if (expiry.isNegative() || expiry.isZero()) {
            throw new IllegalArgumentException("expiry must be positive: " + expiry);
        }
        this.ports = ports;
        this.expiry = expiry;
        this.runs = new ReviewRunRepository(ports.dataSource(), ports.findings());
    }

    /** Deletes the expired run directories nothing uses. A directory that fails to delete is logged and kept. */
    public Swept sweep() throws IOException {
        Path base = ports.runBaseDir();
        if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) {
            return new Swept(List.of(), List.of());
        }
        JobQueue queue = ports.queue().get();
        Instant cutoff = ports.clock().instant().minus(expiry);
        Set<JobId> unmerged = Set.copyOf(runs.promotedNotMerged());
        Set<Path> recordingsInUse = recordingsInUse(queue, base);

        List<Path> deleted = new ArrayList<>();
        List<Path> kept = new ArrayList<>();
        List<Path> entries = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(base)) {
            stream.forEach(entries::add);
        }
        entries.sort(null);
        for (Path dir : entries) {
            String name = dir.getFileName().toString();
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || !Ulid.isValid(name)) {
                continue;
            }
            JobId id = JobId.of(name);
            Optional<Job> job = queue.findById(id);
            if (job.isEmpty()) {
                continue;
            }
            if (inUse(job.get(), cutoff, unmerged, recordingsInUse, dir)) {
                kept.add(dir);
                continue;
            }
            try {
                ReviewFiles.deleteTree(dir);
                deleted.add(dir);
                log.log(System.Logger.Level.INFO, "Deleted the expired run directory " + dir);
                discardDraftsOfResumable(job.get());
            } catch (IOException e) {
                log.log(System.Logger.Level.WARNING, "Could not delete the expired run directory " + dir, e);
                kept.add(dir);
            }
        }
        return new Swept(deleted, kept);
    }

    /**
     * A review that ended budget-exceeded or interrupted could be resumed until now, so its live drafts were kept.
     * Without its run directory it never will be (F9-5), so they go, as they do for a review that ends for good.
     */
    private void discardDraftsOfResumable(Job job) {
        if (job.type() != JobType.REVIEW
                || !RESUMABLE.contains(job.status())
                || ports.drafts().isEmpty()) {
            return;
        }
        try {
            int discarded = ports.drafts().get().discardDrafts(job.id());
            log.log(System.Logger.Level.INFO, "Discarded " + discarded + " drafts of the expired review " + job.id());
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "Could not discard the drafts of the expired review " + job.id(), e);
        }
    }

    private boolean inUse(Job job, Instant cutoff, Set<JobId> unmerged, Set<Path> recordingsInUse, Path dir) {
        if (LIVE.contains(job.status())) {
            return true;
        }
        Instant last = job.finished().or(job::started).orElse(job.created());
        if (last.isAfter(cutoff)) {
            return true;
        }
        if (unmerged.contains(job.id())) {
            return true;
        }
        if (recordingsInUse.contains(dir.normalize())) {
            return true;
        }
        return job.type() == JobType.REVIEW
                && runs.find(job.id()).filter(this::anchorsUseItsHead).isPresent();
    }

    private boolean anchorsUseItsHead(ReviewRuns.ReviewRun run) {
        CommitSha head = run.head();
        return ports.findings().findings(run.pr()).stream()
                .map(FindingView::anchors)
                .flatMap(List::stream)
                .anyMatch(a -> a.commit().equals(head));
    }

    /**
     * The sync run directories whose recording a review could still need: the one {@link ReviewSources#replays}
     * finds for the head of each PR's latest snapshot, and for the head of each queued or running review.
     */
    private Set<Path> recordingsInUse(JobQueue queue, Path base) {
        ReplaySource replays = ReviewSources.replays(() -> queue, base);
        Set<Path> inUse = new HashSet<>();
        for (PrNumber pr : ports.snapshots().list()) {
            ports.snapshots()
                    .latest(pr)
                    .map(PrSnapshot::head)
                    .flatMap(head -> replays.replayDirectory(pr, head))
                    .ifPresent(replay -> inUse.add(runOf(replay, base)));
        }
        for (JobStatus status : LIVE) {
            for (Job job : queue.list(JobFilter.byStatus(status))) {
                if (job.type() == JobType.REVIEW
                        && job.prNumber().isPresent()
                        && job.headSha().filter(h -> !h.isBlank()).isPresent()) {
                    PrNumber pr = PrNumber.of(job.prNumber().getAsInt());
                    replays.replayDirectory(pr, CommitSha.of(job.headSha().get()))
                            .ifPresent(replay -> inUse.add(runOf(replay, base)));
                }
            }
        }
        return inUse;
    }

    /** {@code <base>/<job>/control/replay} to {@code <base>/<job>}. */
    private static Path runOf(Path replay, Path base) {
        Path relative = base.relativize(replay);
        return base.resolve(relative.getName(0)).normalize();
    }
}
