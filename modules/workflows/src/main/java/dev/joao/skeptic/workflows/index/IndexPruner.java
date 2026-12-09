package dev.joao.skeptic.workflows.index;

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
import java.util.ArrayList;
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
 *   <li>the head and merge-base of every snapshot of an open PR (one whose latest snapshot is not {@code CLOSED} or
 *       {@code MERGED}), and every commit its findings' anchors use
 *   <li>the head and merge-base of every open review (queued, running, or resumable: interrupted or over budget), and
 *       its PR's finding anchors
 *   <li>the commits of queued and running index jobs
 *   <li>master: its tip and the latest two indexed commits on it ({@value #MASTER}), so the facts of the previous
 *       nightly stay while the new one indexes
 * </ul>
 *
 * <p>Everything else is deleted, except a run that is indexing, which {@link IndexStore#prune} never touches.
 */
public final class IndexPruner {
    /** Master in Skeptic's main clone, as sync fetches it. */
    public static final String MASTER = "refs/remotes/origin/master";

    private static final Set<JobStatus> OPEN_REVIEW =
            Set.of(JobStatus.QUEUED, JobStatus.RUNNING, JobStatus.INTERRUPTED, JobStatus.BUDGET_EXCEEDED);
    private static final Set<JobStatus> LIVE = Set.of(JobStatus.QUEUED, JobStatus.RUNNING);
    private static final Set<String> CLOSED_STATES = Set.of("CLOSED", "MERGED");

    /**
     * What the pruner reads.
     *
     * @param queue the job queue, supplied late since the queue is built after its handlers
     * @param git the main clone, for master
     */
    public record Ports(
            PrSnapshots snapshots,
            FindingQuery findings,
            Supplier<JobQueue> queue,
            GitObjects git,
            DataSource indexDb) {}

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
        for (PrNumber pr : ports.snapshots().list()) {
            Optional<PrSnapshot> latest = ports.snapshots().latest(pr);
            if (latest.isPresent() && isOpen(latest.get())) {
                ports.snapshots().history(pr).forEach(s -> addPins(keep, s));
                anchorsOf.add(pr);
            }
        }
        JobQueue queue = ports.queue().get();
        for (Job job : jobs(queue, OPEN_REVIEW, JobType.REVIEW)) {
            Optional<CommitSha> head = head(job);
            head.ifPresent(keep::add);
            if (job.prNumber().isPresent()) {
                PrNumber pr = PrNumber.of(job.prNumber().getAsInt());
                anchorsOf.add(pr);
                head.flatMap(h -> ports.snapshots().at(pr, h)).ifPresent(s -> addPins(keep, s));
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

    /** Master's tip and the latest two indexed commits on it, newest first. */
    List<CommitSha> master() {
        Optional<CommitSha> tip = ports.git().resolve(MASTER);
        if (tip.isEmpty()) {
            return List.of();
        }
        List<CommitSha> kept = new ArrayList<>(List.of(tip.get()));
        List<CommitSha> indexed = new ArrayList<>(store.commits());
        int onMaster = 0;
        for (int i = indexed.size() - 1; i >= 0 && onMaster < 2; i--) {
            CommitSha commit = indexed.get(i);
            if (commit.equals(tip.get()) || ports.git().isAncestor(commit, tip.get())) {
                onMaster++;
                if (!kept.contains(commit)) {
                    kept.add(commit);
                }
            }
        }
        return kept;
    }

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
