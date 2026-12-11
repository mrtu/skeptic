package dev.joao.skeptic.workflows.index;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.index.IndexReport;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Enqueued;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobOutcome;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.StageResult;
import dev.joao.skeptic.workflows.analyse.AnalyseTrigger;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;

/**
 * Decides which commits to index (DESIGN §5.1, §6.2): the head and merge-base of every PR head a sync pinned, once the
 * sync succeeds, and nightly master's tip, with a catch-up of open PRs whose commits are not indexed and a prune.
 *
 * <p>Index jobs carry the commit as their head, no PR and params {@code {}}, so the queue keeps one live job per
 * commit whichever PRs share it. A commit already {@code READY}, or whose latest run failed, is not enqueued (WF4-4).
 *
 * <p>{@link #subscribe} follows the job events. A sync's {@code succeeded} event is handled on the scheduler's own
 * thread, never on the queue worker that emitted it.
 */
public final class IndexScheduler implements AutoCloseable {
    private static final System.Logger log = System.getLogger(IndexScheduler.class.getName());
    private static final String SUCCEEDED = JobOutcome.eventType(JobStatus.SUCCEEDED);

    /**
     * What the scheduler reads.
     *
     * @param queue the job queue, supplied late since the queue is built after its handlers
     * @param git the main clone, for master's tip
     */
    public record Ports(Supplier<JobQueue> queue, PrSnapshots snapshots, GitObjects git, DataSource indexDb) {}

    /** What a nightly run did. */
    public record Nightly(List<CommitSha> enqueued, IndexPruner.Pruned pruned) {
        public Nightly {
            enqueued = List.copyOf(enqueued);
        }
    }

    private final Ports ports;
    private final IndexPruner pruner;
    private final IndexStore store;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("index-scheduler").daemon().factory());
    private volatile JobEventStream.@Nullable Subscription subscription;
    private volatile @Nullable AnalyseTrigger analyse;

    public IndexScheduler(Ports ports, IndexPruner pruner) {
        this.ports = ports;
        this.pruner = pruner;
        this.store = new IndexStore(ports.indexDb());
    }

    /**
     * The analyse hook (WF-5): from now on, a sync whose head and merge-base are both indexed already, and an index
     * that ends making the last of a synced PR's two sides ready, enqueue the analyse of that PR head.
     */
    public void analyseWith(AnalyseTrigger trigger) {
        this.analyse = trigger;
    }

    /** Enqueues the index of every sync that succeeds from now on, until {@link #close()}. */
    public void subscribe(JobEventStream events) {
        subscription = events.subscribe(this::onEvent);
    }

    private void onEvent(JobEvent event) {
        if (!SUCCEEDED.equals(event.type()) || executor.isShutdown()) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    afterSync(event.job());
                    afterIndex(event.job());
                } catch (RuntimeException e) {
                    log.log(System.Logger.Level.WARNING, "Could not enqueue the index after job " + event.job(), e);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // Closing
        }
    }

    /**
     * Enqueues the index of the head and merge-base a succeeded sync pinned, at the sync's priority. Anything but a
     * succeeded sync is ignored. Returns the commits enqueued, a live job for the commit included.
     */
    public List<CommitSha> afterSync(JobId sync) {
        JobQueue queue = ports.queue().get();
        Optional<Job> job = queue.findById(sync);
        if (job.isEmpty()
                || job.get().type() != JobType.SYNC
                || job.get().status() != JobStatus.SUCCEEDED
                || job.get().prNumber().isEmpty()) {
            return List.of();
        }
        PrNumber pr = PrNumber.of(job.get().prNumber().getAsInt());
        List<StageResult> stages = queue.stages(sync);
        Optional<CommitSha> head = pinnedHead(job.get(), stages);
        if (head.isEmpty()) {
            return List.of();
        }
        Set<CommitSha> commits = new LinkedHashSet<>();
        commits.add(head.get());
        Optional<PrSnapshot> snapshot = ports.snapshots().at(pr, head.get());
        snapshot.map(PrSnapshot::mergeBase)
                .or(() -> payload(stages, "job-clone").flatMap(IndexScheduler::sha))
                .ifPresent(commits::add);
        List<CommitSha> enqueued = enqueue(commits, job.get().priority());
        // Both sides indexed already: the analyse runs at once (WF-5)
        AnalyseTrigger trigger = analyse;
        if (trigger != null) {
            trigger.afterIndexes(pr, head.get(), job.get().priority());
        }
        return enqueued;
    }

    /**
     * After an index job succeeded, enqueues the analyse of each synced PR head whose merge-base and head it made both
     * ready (WF-5). Anything but a succeeded index job, or no analyse hook, does nothing.
     */
    public void afterIndex(JobId index) {
        AnalyseTrigger trigger = analyse;
        if (trigger == null) {
            return;
        }
        Optional<Job> job = ports.queue().get().findById(index);
        if (job.isEmpty() || job.get().type() != JobType.INDEX || job.get().status() != JobStatus.SUCCEEDED) {
            return;
        }
        job.get()
                .headSha()
                .flatMap(IndexScheduler::sha)
                .ifPresent(commit -> trigger.afterIndex(commit, job.get().priority()));
    }

    /**
     * The nightly run: prunes, then enqueues master's tip and the pins of the latest snapshot of every open PR that
     * are not indexed. Master's tip is what the last sync fetched.
     */
    public Nightly nightly() {
        Set<CommitSha> commits = new LinkedHashSet<>();
        Optional<CommitSha> tip = Optional.empty();
        try {
            tip = ports.git().resolve(IndexPruner.MASTER);
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "Could not resolve " + IndexPruner.MASTER + ", master is skipped", e);
        }
        // Recorded first, so the prune keeps the tip being indexed and the one before it (WF4-3)
        tip.ifPresent(pruner::recordMasterTip);
        IndexPruner.Pruned pruned = pruner.prune();
        tip.ifPresent(commits::add);
        for (PrSnapshot s : pruner.openPrs()) {
            commits.add(s.head());
            commits.add(s.mergeBase());
        }
        return new Nightly(enqueue(commits, JobPriority.NIGHTLY), pruned);
    }

    /**
     * Enqueues the index of each commit not {@code READY} and whose latest run did not fail (WF4-4: a commit that
     * times out, or has no Java file, would get a new run after every sync and every night). A failed commit is
     * indexed again only when asked, with {@code {"reindex": true}}, and the skip is logged. A run that was only
     * stopped ({@link IndexStore#onlyStopped}: cancelled, interrupted, or {@code index.db} busy) is not a failure and
     * is enqueued again (wave M3b review, NX-3, NX-4). Returns those enqueued.
     */
    public List<CommitSha> enqueue(Set<CommitSha> commits, JobPriority priority) {
        JobQueue queue = ports.queue().get();
        List<CommitSha> enqueued = new ArrayList<>();
        for (CommitSha commit : commits) {
            Optional<IndexReport> report = store.report(commit);
            if (report.isPresent() && report.get().state() == IndexStatus.State.READY) {
                continue;
            }
            if (report.isPresent()
                    && report.get().state() == IndexStatus.State.FAILED
                    && !IndexStore.onlyStopped(report.get())) {
                log.log(
                        System.Logger.Level.INFO,
                        "Index of " + commit.shortHex() + " not enqueued: its latest run failed ("
                                + report.get().error().orElse("no reason") + "). Index it again by hand");
                continue;
            }
            Enqueued result =
                    queue.submit(new EnqueueRequest(JobType.INDEX, OptionalInt.empty(), commit.hex(), "{}", priority));
            log.log(
                    System.Logger.Level.INFO,
                    "Index of " + commit.shortHex() + (result.created() ? " enqueued as " : " already queued as ")
                            + result.job().id());
            enqueued.add(commit);
        }
        return enqueued;
    }

    private static Optional<CommitSha> pinnedHead(Job job, List<StageResult> stages) {
        Optional<CommitSha> fromRefs = payload(stages, "refs").flatMap(p -> {
            try {
                return Optional.ofNullable(SyncParams.parse(p).head());
            } catch (RuntimeException e) {
                return Optional.empty();
            }
        });
        return fromRefs.or(() -> job.headSha().flatMap(IndexScheduler::sha));
    }

    private static Optional<String> payload(List<StageResult> stages, String stage) {
        return stages.stream().filter(s -> s.stage().equals(stage)).findFirst().flatMap(StageResult::payload);
    }

    private static Optional<CommitSha> sha(String text) {
        try {
            return Optional.of(CommitSha.of(text.strip()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Stops following events and waits briefly for an enqueue under way. */
    @Override
    public void close() {
        JobEventStream.Subscription current = subscription;
        if (current != null) {
            current.close();
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
