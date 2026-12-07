package dev.joao.skeptic.workflows.review;

import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.StageResult;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The review's {@link JobLookup} and {@link ReplaySource} over the job queue. The queue is supplied lazily, because the
 * queue is built from the handlers.
 */
public final class ReviewSources {
    private ReviewSources() {}

    public static JobLookup jobs(Supplier<JobQueue> queue) {
        return id -> queue.get().findById(id);
    }

    /**
     * The replay data of the newest succeeded {@code sync} of the PR whose {@code refs} stage pinned {@code head}:
     * {@code <runBaseDir>/<sync job>/control/replay} (WF-1).
     */
    public static ReplaySource replays(Supplier<JobQueue> queue, Path runBaseDir) {
        return (pr, head) -> {
            JobQueue jobs = queue.get();
            return jobs.list(JobFilter.forPr(pr.value())).stream()
                    .filter(j -> j.type() == JobType.SYNC && j.status() == JobStatus.SUCCEEDED)
                    .sorted(Comparator.comparing(Job::created).reversed())
                    .filter(j -> pinnedHead(jobs, j, pr).filter(head::equals).isPresent())
                    .map(j -> runBaseDir.resolve(j.id().value()).resolve("control/replay"))
                    .filter(Files::isDirectory)
                    .findFirst();
        };
    }

    private static Optional<CommitSha> pinnedHead(JobQueue jobs, Job sync, PrNumber pr) {
        return jobs.stages(sync.id()).stream()
                .filter(s -> s.stage().equals("refs"))
                .map(StageResult::payload)
                .flatMap(Optional::stream)
                .findFirst()
                .flatMap(payload -> {
                    try {
                        SyncParams params = SyncParams.parse(payload);
                        return params.pr().equals(pr) ? Optional.ofNullable(params.head()) : Optional.empty();
                    } catch (RuntimeException e) {
                        return Optional.empty();
                    }
                });
    }
}
