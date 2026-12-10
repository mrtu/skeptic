package dev.joao.skeptic.workflows.index;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import javax.sql.DataSource;

/**
 * Prunes {@code index.db} to the commits something still uses (DESIGN §12), the keep-set:
 *
 * <ul>
 *   <li>the head and merge-base of the latest {@value #SNAPSHOTS_KEPT} snapshots of an open PR (one whose latest
 *       snapshot is not {@code CLOSED} or {@code MERGED}, synced within {@link #STALE} of the newest sync of any PR),
 *       and every commit its findings' anchors use (WF4-4)
 *   <li>the head and merge-base of every open review (queued, running, or resumable: interrupted or over budget), and
 *       its PR's finding anchors. A review with no head keeps its PR's latest snapshot's (WF4-4)
 *   <li>the commits of queued and running index jobs
 *   <li>master: its tip, the newest tip the nightly recorded and the latest two recorded whose index is ready
 *       ({@link MasterTips}, WF4-3, N19-4), so the facts of the previous nightly stay while the new one indexes. A merge-base of a PR is on master too, and is not one of them
 * </ul>
 *
 * <p>Everything else is deleted, except a run that is indexing, which {@link IndexStore#prune} never touches.
 */
public final class IndexPruner {
    private static final System.Logger log = System.getLogger(IndexPruner.class.getName());

    /** Master in Skeptic's main clone, as sync fetches it. */
    public static final String MASTER = "refs/remotes/origin/master";

    /** How many of an open PR's snapshots keep their commits, newest first (WF4-4). */
    public static final int SNAPSHOTS_KEPT = 3;

    /**
     * A PR whose latest sync is this much older than the newest sync of any PR counts as closed (WF4-4): its state is
     * what GitHub said then, and it was most likely merged since. Measured against the syncs, not a clock, so a
     * laptop left off for a month keeps what it had.
     */
    public static final Duration STALE = Duration.ofDays(30);

    private static final Set<JobStatus> OPEN_REVIEW =
            Set.of(JobStatus.QUEUED, JobStatus.RUNNING, JobStatus.INTERRUPTED, JobStatus.BUDGET_EXCEEDED);
    private static final Set<JobStatus> LIVE = Set.of(JobStatus.QUEUED, JobStatus.RUNNING);
    private static final Set<String> CLOSED_STATES = Set.of("CLOSED", "MERGED");

    /**
     * What the pruner reads.
     *
     * @param queue the job queue, supplied late since the queue is built after its handlers
     * @param git the main clone, for master
     * @param tips the master tips the nightly recorded: the app passes {@link MasterTips#sqlite}
     */
    public record Ports(
            PrSnapshots snapshots,
            FindingQuery findings,
            Supplier<JobQueue> queue,
            GitObjects git,
            DataSource indexDb,
            MasterTips tips) {

        /** With the tips kept in memory only, lost at a restart. The app should pass {@link MasterTips#sqlite}. */
        public Ports(
                PrSnapshots snapshots,
                FindingQuery findings,
                Supplier<JobQueue> queue,
                GitObjects git,
                DataSource indexDb) {
            this(snapshots, findings, queue, git, indexDb, MasterTips.inMemory());
        }
    }

    /** What a prune kept and deleted. */
    public record Pruned(Set<CommitSha> keep, List<CommitSha> pruned) {
        public Pruned {
            keep = Set.copyOf(keep);
            pruned = List.copyOf(pruned);
        }
    }

    private final Ports ports;
    private final IndexStore store;

    public IndexPruner(Ports ports) {
        this.ports = ports;
        this.store = new IndexStore(ports.indexDb());
    }

    /** Deletes every indexed commit outside the keep-set. */
    public Pruned prune() {
        Set<CommitSha> keep = keepSet();
        return new Pruned(keep, store.prune(keep));
    }

    /** The commits to keep, in no particular order. */
    public Set<CommitSha> keepSet() {
        Set<CommitSha> keep = new LinkedHashSet<>();
        Set<PrNumber> anchorsOf = new LinkedHashSet<>();
        for (PrSnapshot latest : openPrs()) {
            ports.snapshots().history(latest.pr()).stream()
                    .limit(SNAPSHOTS_KEPT)
                    .forEach(s -> addPins(keep, s));
            anchorsOf.add(latest.pr());
        }
        JobQueue queue = ports.queue().get();
        for (Job job : jobs(queue, OPEN_REVIEW, JobType.REVIEW)) {
            Optional<CommitSha> head = head(job);
            head.ifPresent(keep::add);
            if (job.prNumber().isPresent()) {
                PrNumber pr = PrNumber.of(job.prNumber().getAsInt());
                anchorsOf.add(pr);
                // A review enqueued without a head reviews the PR's latest snapshot (WF4-4)
                head.map(h -> ports.snapshots().at(pr, h))
                        .orElseGet(() -> ports.snapshots().latest(pr))
                        .ifPresent(s -> addPins(keep, s));
            }
        }
        jobs(queue, LIVE, JobType.INDEX).forEach(job -> head(job).ifPresent(keep::add));
        for (PrNumber pr : anchorsOf) {
            for (FindingView finding : ports.findings().findings(pr)) {
                finding.anchors().stream().map(Anchor::commit).forEach(keep::add);
            }
        }
        keep.addAll(master());
        return keep;
    }

    /**
     * The latest snapshot of each open PR synced within {@link #STALE} of the newest sync of any PR (WF4-4). The
     * nightly enqueues these, so it never indexes what the prune would delete.
     */
    public List<PrSnapshot> openPrs() {
        List<PrSnapshot> latest = new ArrayList<>();
        for (PrNumber pr : ports.snapshots().list()) {
            ports.snapshots().latest(pr).ifPresent(latest::add);
        }
        Optional<Instant> newest = latest.stream().map(PrSnapshot::syncedAt).max(Comparator.naturalOrder());
        return latest.stream()
                .filter(IndexPruner::isOpen)
                .filter(s -> newest.isEmpty() || !s.syncedAt().plus(STALE).isBefore(newest.get()))
                .toList();
    }

    /** Records master's tip as the nightly read it, so the prune keeps it rather than a PR's merge-base (WF4-3). */
    public void recordMasterTip(CommitSha tip) {
        ports.tips().record(tip);
    }

    /**
     * Master's tip, the newest tip the nightly recorded (the one being indexed) and the latest {@value #READY_TIPS}
     * recorded tips whose index is {@code READY}, newest first (WF4-3). A tip is recorded when it is enqueued, so one
     * whose index failed must not push the last ready one out (wave M3b review, N19-4). When git fails, the tip is left
     * out and the recorded tips are kept all the same.
     */
    List<CommitSha> master() {
        List<CommitSha> kept = new ArrayList<>();
        try {
            ports.git().resolve(MASTER).ifPresent(kept::add);
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "Could not resolve " + MASTER + ", keeping the recorded tips only", e);
        }
        List<CommitSha> recorded = ports.tips().latest(MasterTips.RECORDED);
        if (!recorded.isEmpty() && !kept.contains(recorded.getFirst())) {
            kept.add(recorded.getFirst());
        }
        int ready = 0;
        for (CommitSha tip : recorded) {
            if (ready == READY_TIPS) {
                break;
            }
            if (store.report(tip)
                    .filter(r -> r.state() == IndexStatus.State.READY)
                    .isPresent()) {
                ready++;
                if (!kept.contains(tip)) {
                    kept.add(tip);
                }
            }
        }
        return kept;
    }

    /** How many of master's ready indexes the prune keeps, besides the one being indexed. */
    static final int READY_TIPS = 2;

    static boolean isOpen(PrSnapshot snapshot) {
        return !CLOSED_STATES.contains(snapshot.context().state().strip().toUpperCase(Locale.ROOT));
    }

    private static void addPins(Set<CommitSha> keep, PrSnapshot snapshot) {
        keep.add(snapshot.head());
        keep.add(snapshot.mergeBase());
    }

    private static List<Job> jobs(JobQueue queue, Set<JobStatus> statuses, JobType type) {
        List<Job> jobs = new ArrayList<>();
        for (JobStatus status : statuses) {
            queue.list(JobFilter.byStatus(status)).stream()
                    .filter(j -> j.type() == type)
                    .forEach(jobs::add);
        }
        return jobs;
    }

    private static Optional<CommitSha> head(Job job) {
        try {
            return job.headSha().map(CommitSha::of);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
