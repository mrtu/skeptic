package dev.joao.skeptic.workflows.analyse;

import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Enqueued;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.internal.analyse.AnalyseStages;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Supplier;
import javax.sql.DataSource;

/**
 * Enqueues the analyse of a synced PR head once its merge-base and head are both indexed (DESIGN §5.1, WF-5): the index
 * scheduler calls it after each sync and each index that ends. A head already analysed with both sides ready is not
 * enqueued again, and the queue keeps one live analyse per (PR, head).
 */
public final class AnalyseTrigger {
    private static final System.Logger LOG = System.getLogger(AnalyseTrigger.class.getName());

    private final Supplier<JobQueue> queue;
    private final PrSnapshots snapshots;
    private final IndexReadiness readiness;
    private final AnalyseStages stages;
    private final StoredPlans plans;

    /**
     * @param queue the job queue, supplied late since it is built after its handlers
     * @param db {@code skeptic.db}, where the analyse stages are recorded
     */
    public AnalyseTrigger(Supplier<JobQueue> queue, PrSnapshots snapshots, IndexReadiness readiness, DataSource db) {
        this.queue = queue;
        this.snapshots = snapshots;
        this.readiness = readiness;
        this.stages = new AnalyseStages(db);
        this.plans = StoredPlans.sqlite(db);
    }

    /**
     * Enqueues the analyse of the PR's head when its merge-base and head are both {@code READY} and it was not analysed
     * with them yet. Returns the job, a live one for the same head included.
     */
    public Optional<Enqueued> afterIndexes(PrNumber pr, CommitSha head, JobPriority priority) {
        Optional<PrSnapshot> snapshot = snapshots.at(pr, head);
        if (snapshot.isEmpty()) {
            return Optional.empty();
        }
        IndexReadiness.Side base = readiness.of(snapshot.get().mergeBase());
        IndexReadiness.Side side = readiness.of(head);
        if (base.state() != IndexReadiness.State.READY || side.state() != IndexReadiness.State.READY) {
            return Optional.empty();
        }
        String ready = base.availability() + "/" + side.availability();
        boolean done = stages.find(pr, head, "facts")
                        .filter(c -> c.indexState().equals(ready))
                        .isPresent()
                && plans.plan(pr, head).isPresent();
        if (done) {
            return Optional.empty();
        }
        Enqueued enqueued = queue.get()
                .submit(new EnqueueRequest(JobType.ANALYSE, OptionalInt.of(pr.value()), head.hex(), "{}", priority));
        LOG.log(
                System.Logger.Level.INFO,
                "Analyse of PR " + pr + " at " + head.shortHex()
                        + (enqueued.created() ? " enqueued as " : " already queued as ")
                        + enqueued.job().id());
        return Optional.of(enqueued);
    }

    /**
     * After an index of {@code commit} ended: the analyse of each PR whose latest snapshot pins it as head or
     * merge-base, when both of its sides are now ready.
     */
    public List<Enqueued> afterIndex(CommitSha commit, JobPriority priority) {
        List<Enqueued> enqueued = new ArrayList<>();
        for (PrNumber pr : snapshots.list()) {
            Optional<PrSnapshot> latest = snapshots.latest(pr);
            if (latest.isPresent()
                    && (latest.get().head().equals(commit)
                            || latest.get().mergeBase().equals(commit))) {
                afterIndexes(pr, latest.get().head(), priority).ifPresent(enqueued::add);
            }
        }
        return enqueued;
    }
}
