package dev.joao.skeptic.app.api.prs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Enqueued;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.StageResult;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * {@code reviewFilePath} in {@code /api/prs/{n}} (review of wave 2c, A1): where the PR's newest succeeded review
 * promoted its file, which {@code skeptic review --wait} prints.
 */
class ReviewFilePathTest {
    private static final PrNumber PR = PrNumber.of(7);

    private final List<Job> jobs = new java.util.ArrayList<>();
    private final Map<JobId, Path> promoted = new java.util.HashMap<>();

    @Test
    void theNewestSucceededReviewWithAPromotedFileNamesThePath() {
        job("01J00000000000000000000001", JobType.REVIEW, JobStatus.SUCCEEDED, Path.of("/reviews/old.md"));
        job("01J00000000000000000000002", JobType.REVIEW, JobStatus.SUCCEEDED, Path.of("/reviews/new.md"));
        job("01J00000000000000000000003", JobType.REVIEW, JobStatus.NEEDS_ATTENTION, Path.of("/reviews/x.md"));
        job("01J00000000000000000000004", JobType.SYNC, JobStatus.SUCCEEDED, null);

        assertThat(controller(true).reviewFilePath(PR)).hasValue("/reviews/new.md");
    }

    @Test
    void noSucceededReviewOrNoReviewStorageMeansNoPath() {
        job("01J00000000000000000000001", JobType.REVIEW, JobStatus.FAILED, Path.of("/reviews/x.md"));
        job("01J00000000000000000000002", JobType.REVIEW, JobStatus.SUCCEEDED, null);

        assertThat(controller(true).reviewFilePath(PR)).isEmpty();
        job("01J00000000000000000000003", JobType.REVIEW, JobStatus.SUCCEEDED, Path.of("/reviews/y.md"));
        assertThat(controller(false).reviewFilePath(PR)).isEmpty();
    }

    private PrsController controller(boolean withRuns) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (withRuns) {
            beans.addBean("reviewRuns", new Runs());
        }
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        return new PrsController(
                snapshots, new Queue(), beans.getBeanProvider(ReviewRuns.class), new PrHeads(snapshots));
    }

    private void job(String id, JobType type, JobStatus status, @Nullable Path file) {
        jobs.add(new Job(
                JobId.of(id),
                type,
                OptionalInt.of(PR.value()),
                Optional.of("a".repeat(40)),
                "{}",
                "h",
                status,
                JobPriority.USER,
                1,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                OptionalInt.empty(),
                OptionalInt.empty(),
                OptionalInt.empty(),
                Instant.parse("2026-12-01T10:00:00Z"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty()));
        if (file != null) {
            promoted.put(JobId.of(id), file);
        }
    }

    private final class Runs implements ReviewRuns {
        @Override
        public Optional<ReviewRun> find(JobId job) {
            Optional<Job> row = jobs.stream().filter(j -> j.id().equals(job)).findFirst();
            return row.filter(j -> j.type() == JobType.REVIEW)
                    .map(j -> new ReviewRun(
                            job,
                            PR,
                            CommitSha.of("a".repeat(40)),
                            CommitSha.of("b".repeat(40)),
                            Path.of("/runs", job.value()),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            0,
                            0,
                            j.status(),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.ofNullable(promoted.get(job)),
                            Optional.empty(),
                            Instant.parse("2026-12-01T10:00:00Z"),
                            Optional.empty()));
        }

        @Override
        public List<Call> calls(JobId job) {
            return List.of();
        }

        @Override
        public List<Denial> denials(JobId job) {
            return List.of();
        }

        @Override
        public List<CanaryHit> canaryHits(JobId job) {
            return List.of();
        }

        @Override
        public List<FindingSubmission> submissions(JobId job) {
            return List.of();
        }
    }

    private final class Queue implements JobQueue {
        @Override
        public Enqueued submit(EnqueueRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Job> findById(JobId id) {
            return jobs.stream().filter(j -> j.id().equals(id)).findFirst();
        }

        @Override
        public List<Job> list(JobFilter filter) {
            return latest(filter, Integer.MAX_VALUE);
        }

        @Override
        public List<Job> latest(JobFilter filter, int limit) {
            return jobs.stream()
                    .filter(j -> filter.status().isEmpty() || filter.status().get() == j.status())
                    .filter(j -> filter.prNumber().isEmpty() || j.prNumber().equals(filter.prNumber()))
                    .sorted(Comparator.comparing((Job j) -> j.id().value()).reversed())
                    .limit(limit)
                    .toList();
        }

        @Override
        public boolean cancel(JobId id) {
            return false;
        }

        @Override
        public boolean resume(JobId id) {
            return false;
        }

        @Override
        public List<StageResult> stages(JobId id) {
            return List.of();
        }

        @Override
        public void registerHandler(JobType type, JobHandler handler) {}

        @Override
        public void start() {}

        @Override
        public void close() {}
    }
}
