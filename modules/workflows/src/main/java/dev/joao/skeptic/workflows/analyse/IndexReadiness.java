package dev.joao.skeptic.workflows.analyse;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.index.IndexReport;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.sql.DataSource;

/** Whether a commit's index can be analysed against, will be, or failed. */
public interface IndexReadiness {

    /** What the analyse job does with a side. */
    enum State {
        /** Indexed: analyse with it. */
        READY,
        /** Queued, indexing, or only stopped and to run again: wait for it ({@code INDEX_NOT_READY}). */
        PENDING,
        /** Failed: analyse without it, the plan marked index-unavailable. */
        UNAVAILABLE
    }

    /**
     * One side.
     *
     * @param availability how the analysers see it
     * @param queued for a pending side, whether an index job for it is queued or running
     * @param reason in words, for the job's reason and the plan
     */
    record Side(CommitSha commit, State state, IndexAvailability availability, boolean queued, String reason) {}

    Side of(CommitSha commit);

    /** Asks for the commit's index, for a pending side whose index is neither queued nor running. */
    void request(CommitSha commit, JobPriority priority);

    /**
     * The index store's lifecycle and the queue: a run that was only stopped (cancelled, interrupted, {@code index.db}
     * busy) is pending, as the index scheduler runs it again (wave M3b review, NX-3), and any other failure is
     * unavailable.
     */
    static IndexReadiness of(DataSource indexDb, Supplier<JobQueue> queue) {
        IndexStore store = new IndexStore(indexDb);
        return new IndexReadiness() {
            @Override
            public Side of(CommitSha commit) {
                Optional<IndexReport> report = store.report(commit);
                if (report.isEmpty()) {
                    boolean queued = queued(commit);
                    return new Side(
                            commit,
                            State.PENDING,
                            IndexAvailability.NOT_INDEXED,
                            queued,
                            queued ? "its index is queued" : "it is not indexed");
                }
                IndexStatus.State state = report.get().state();
                return switch (state) {
                    case READY -> new Side(commit, State.READY, IndexAvailability.READY, false, "indexed");
                    case INDEXING ->
                        new Side(commit, State.PENDING, IndexAvailability.INDEXING, true, "it is being indexed");
                    case FAILED ->
                        IndexStore.onlyStopped(report.get())
                                ? new Side(
                                        commit,
                                        State.PENDING,
                                        IndexAvailability.FAILED,
                                        queued(commit),
                                        "its index was stopped and runs again")
                                : new Side(
                                        commit, State.UNAVAILABLE, IndexAvailability.FAILED, false, "its index failed");
                };
            }

            @Override
            public void request(CommitSha commit, JobPriority priority) {
                queue.get()
                        .submit(new EnqueueRequest(JobType.INDEX, OptionalInt.empty(), commit.hex(), "{}", priority));
            }

            private boolean queued(CommitSha commit) {
                JobQueue jobs = queue.get();
                return Stream.of(JobStatus.QUEUED, JobStatus.RUNNING)
                        .flatMap(status -> jobs.list(JobFilter.byStatus(status)).stream())
                        .anyMatch(j -> j.type() == JobType.INDEX
                                && j.headSha().filter(commit.hex()::equals).isPresent());
            }
        };
    }
}
