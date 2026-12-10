package dev.joao.skeptic.app.api.prs;

import dev.joao.skeptic.app.api.findings.WorkspaceReviewFiles;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Enqueued;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.StageResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;

/** Jobs, snapshots, review files and a counting job queue for the review status and history tests (UX-3). */
final class ReviewStatusFixtures {

    static final Path FIXTURES = repo().resolve("fixtures/app/review-status");

    private ReviewStatusFixtures() {}

    static CommitSha sha(char c) {
        return CommitSha.of(String.valueOf(c).repeat(40));
    }

    /** A review file from {@code fixtures/app/review-status}, as the reviews directory would give it. */
    static WorkspaceReviewFiles.Read fixture(String name) {
        Path path = FIXTURES.resolve(name);
        try {
            return new WorkspaceReviewFiles.Read(path, Files.readAllBytes(path));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A review file of {@code pr} reviewed at {@code head} with {@code verdict}, and no log. */
    static WorkspaceReviewFiles.Read reviewFile(int pr, CommitSha head, String verdict) {
        String text = String.join(
                "\n",
                "# PR #" + pr + " Review - Status",
                "",
                "| Review metadata | |",
                "|---|---|",
                "| PR | [#" + pr + "](https://github.com/example/repo/pull/" + pr + ") |",
                "| Reviewed at head | `" + head.hex() + "` |",
                "| Base SHA | `" + "e".repeat(40) + "` |",
                "| Review performed | 2026-12-01 |",
                "| Skill version | 2026-09-09 |",
                "| Verdict | " + verdict + " |",
                "",
                "## Summary",
                "",
                "Fine.",
                "",
                "## Verdict",
                "",
                "**" + verdict + ".**",
                "");
        return new WorkspaceReviewFiles.Read(
                Path.of("NO-ISSUE_pr_" + pr + "_review.md"), text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    static PrSnapshot snapshot(int n, CommitSha head) {
        PrNumber pr = PrNumber.of(n);
        PrContext context = new PrContext(
                pr, "PR " + n, "someone", "body", "OPEN", "master", sha('b'), List.of(), List.of(), List.of(),
                List.of());
        return new PrSnapshot(
                pr,
                "PR " + n,
                "someone",
                "https://github.com/example/repo/pull/" + n,
                "master",
                head,
                sha('b'),
                sha('c'),
                Instant.parse("2026-12-01T10:00:00Z"),
                context);
    }

    /** A job builder with the fields the history reads. */
    static final class JobBuilder {
        private final String id;
        private final JobType type;
        private int pr = 1;
        private Optional<String> head = Optional.of("a".repeat(40));
        private String params = "{}";
        private JobStatus status = JobStatus.SUCCEEDED;
        private Optional<String> model = Optional.empty();
        private Optional<String> effort = Optional.empty();
        private Optional<BigDecimal> cost = Optional.empty();
        private OptionalInt turns = OptionalInt.empty();
        private Instant created = Instant.parse("2026-12-01T10:00:00Z");
        private Optional<Instant> started = Optional.empty();

        JobBuilder(String id, JobType type) {
            this.id = id;
            this.type = type;
        }

        JobBuilder pr(int value) {
            pr = value;
            return this;
        }

        JobBuilder head(CommitSha value) {
            head = Optional.of(value.hex());
            return this;
        }

        JobBuilder head(String value) {
            head = Optional.of(value);
            return this;
        }

        JobBuilder params(String value) {
            params = value;
            return this;
        }

        JobBuilder status(JobStatus value) {
            status = value;
            return this;
        }

        JobBuilder model(String model, String effort) {
            this.model = Optional.of(model);
            this.effort = Optional.of(effort);
            return this;
        }

        JobBuilder cost(String usd, int turns) {
            this.cost = Optional.of(new BigDecimal(usd));
            this.turns = OptionalInt.of(turns);
            return this;
        }

        /** Created and started at {@code at}. */
        JobBuilder at(String at) {
            created = Instant.parse(at);
            started = Optional.of(created);
            return this;
        }

        /** Created at {@code at}, never started. */
        JobBuilder queuedAt(String at) {
            created = Instant.parse(at);
            started = Optional.empty();
            return this;
        }

        Job build() {
            return new Job(
                    JobId.of(id),
                    type,
                    OptionalInt.of(pr),
                    head,
                    params,
                    "hash",
                    status,
                    JobPriority.USER,
                    1,
                    Optional.empty(),
                    model,
                    effort,
                    Optional.empty(),
                    Optional.empty(),
                    cost,
                    OptionalInt.empty(),
                    OptionalInt.empty(),
                    turns,
                    created,
                    started,
                    status.isTerminal() ? started : Optional.empty(),
                    Optional.empty());
        }
    }

    /** A ULID for test job {@code n}. */
    static String id(int n) {
        return String.format("01J0000000000000000000%04d", n);
    }

    static JobBuilder job(int n, JobType type) {
        return new JobBuilder(id(n), type);
    }

    /** A job queue over a fixed list of jobs that counts every read. */
    static final class CountingQueue implements JobQueue {
        final List<Job> jobs = new ArrayList<>();
        final AtomicInteger reads = new AtomicInteger();

        @Override
        public Enqueued submit(EnqueueRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Job> findById(JobId id) {
            reads.incrementAndGet();
            return jobs.stream().filter(j -> j.id().equals(id)).findFirst();
        }

        @Override
        public List<Job> list(JobFilter filter) {
            reads.incrementAndGet();
            return jobs.stream()
                    .filter(j -> filter.status().isEmpty() || filter.status().get() == j.status())
                    .filter(j -> filter.prNumber().isEmpty() || j.prNumber().equals(filter.prNumber()))
                    .toList();
        }

        @Override
        public List<Job> latest(JobFilter filter, int limit) {
            return list(filter).stream()
                    .sorted(java.util.Comparator.comparing((Job j) -> j.id().value())
                            .reversed())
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

    private static Path repo() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isDirectory(dir.resolve("fixtures/app"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException(
                "no repository root above " + Path.of("").toAbsolutePath());
    }
}
