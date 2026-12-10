package dev.joao.skeptic.workflows.export;

import static dev.joao.skeptic.workflows.export.ExportHarness.HEAD;
import static dev.joao.skeptic.workflows.export.ExportHarness.PR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.export.ExportRequest;
import dev.joao.skeptic.findings.export.ExportResult;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.TestDatabase;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Through the real queue (DESIGN §5.3): an {@code export} and a {@code review} of one PR never run at once, whichever
 * started first, and the one that waits runs once the other ended. Latches only: a job of another PR, queued after
 * the waiting one, proves the waiting one was passed over while the lock was held.
 */
class ExportLockTest {
    private static final PrNumber OTHER = PrNumber.of(102);
    private static final long WAIT_SECONDS = 30;

    @TempDir
    Path temp;

    private ExportHarness h;
    private TestDatabase queueDb;
    private JobQueue queue;
    private final LatchedEvents events = new LatchedEvents();
    /** What ran, in order: {@code "review-start 101"}, {@code "export-end 101"}... */
    private final List<String> order = new CopyOnWriteArrayList<>();

    private final CountDownLatch exportEntered = new CountDownLatch(1);
    private volatile CountDownLatch exportRelease = new CountDownLatch(0);
    private final Map<Integer, CountDownLatch> reviewEntered =
            new ConcurrentHashMap<>(Map.of(101, new CountDownLatch(1), 102, new CountDownLatch(1)));
    private volatile CountDownLatch reviewRelease = new CountDownLatch(0);
    private final CountDownLatch syncRan = new CountDownLatch(1);

    @BeforeEach
    void setUp() throws Exception {
        h = new ExportHarness(temp);
        queueDb = TestDatabase.create(JobsModule.SCHEMA);
        queue = JobsModule.queue(
                queueDb.dataSource(), h.clock, h.ids, events, JobsModule.costLedger(queueDb.dataSource()));
        JobQueue q = queue;
        queue.registerHandler(
                JobType.EXPORT,
                new ExportHandler(
                        h.settings(), new ExportHandler.Ports(q::findById, new Gated(h.exporter), h.edits, events)));
        queue.registerHandler(JobType.REVIEW, new Review());
        queue.registerHandler(JobType.SYNC, new Sentinel());
        queue.start();
    }

    @AfterEach
    void tearDown() {
        exportRelease.countDown();
        reviewRelease.countDown();
        queue.close();
        queueDb.close();
        h.close();
    }

    /** The real exporter, held at its start until {@link #exportRelease} opens. */
    private final class Gated implements Exporter {
        private final Exporter delegate;

        Gated(Exporter delegate) {
            this.delegate = delegate;
        }

        @Override
        public ExportResult export(ExportRequest request) {
            order.add("export-start " + request.pr().value());
            exportEntered.countDown();
            await(exportRelease);
            ExportResult result = delegate.export(request);
            order.add("export-end " + request.pr().value());
            return result;
        }

        @Override
        public Optional<ExportResult.Exported> recover(ExportRequest request) {
            return delegate.recover(request);
        }

        @Override
        public Optional<ExportResult> refusal(PrNumber pr, Path reviewFile) {
            return delegate.refusal(pr, reviewFile);
        }
    }

    /** A review that records when it runs, held for PR 101 until {@link #reviewRelease} opens. */
    private final class Review implements JobHandler {
        @Override
        public void handle(JobId job, String params, JobContext context) {
            int pr = queue.findById(job).orElseThrow().prNumber().orElseThrow();
            order.add("review-start " + pr);
            reviewEntered.get(pr).countDown();
            if (pr == PR.value()) {
                await(reviewRelease);
            }
            order.add("review-end " + pr);
        }

        @Override
        public boolean isDeterministic() {
            return false;
        }
    }

    /** A deterministic job of another PR: once it ran, every queued deterministic job before it was looked at. */
    private final class Sentinel implements JobHandler {
        @Override
        public void handle(JobId job, String params, JobContext context) {
            syncRan.countDown();
        }

        @Override
        public boolean isDeterministic() {
            return true;
        }
    }

    /** The queue's events, with a latch per (job, type) a test can wait on. */
    private static final class LatchedEvents implements JobEvents {
        private final Map<String, CountDownLatch> latches = new ConcurrentHashMap<>();
        private final List<JobEvent> emitted = new CopyOnWriteArrayList<>();

        @Override
        public JobEvent emit(JobId job, String type, String summary, OptionalLong traceOffset) {
            JobEvent event =
                    new JobEvent(job, emitted.size() + 1L, java.time.Instant.EPOCH, type, summary, traceOffset);
            emitted.add(event);
            latch(job, type).countDown();
            return event;
        }

        CountDownLatch latch(JobId job, String type) {
            return latches.computeIfAbsent(job.value() + " " + type, k -> new CountDownLatch(1));
        }
    }

    private Job submit(JobType type, PrNumber pr) {
        return queue.enqueue(new EnqueueRequest(
                type, OptionalInt.of(pr.value()), type == JobType.REVIEW ? HEAD.hex() : "", "{}", JobPriority.USER));
    }

    private JobStatus status(Job job) {
        return queue.findById(job.id()).orElseThrow().status();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("latch").isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private void awaitEnded(Job job, String type) {
        await(events.latch(job.id(), type));
    }

    @Test
    void anExportWaitsForTheRunningReviewOfItsPr() throws Exception {
        h.severityOfW1();
        reviewRelease = new CountDownLatch(1);
        Job review = submit(JobType.REVIEW, PR);
        await(reviewEntered.get(PR.value()));

        Job export = submit(JobType.EXPORT, PR);
        submit(JobType.SYNC, OTHER);
        await(syncRan);

        // The sentinel queued after the export ran: the export was passed over, not missed
        assertThat(status(export)).isEqualTo(JobStatus.QUEUED);
        assertThat(exportEntered.getCount()).isEqualTo(1);
        reviewRelease.countDown();
        awaitEnded(export, "succeeded");

        assertThat(order).containsExactly("review-start 101", "review-end 101", "export-start 101", "export-end 101");
        assertThat(status(review)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(h.edits.pending(PR)).isEmpty();
    }

    @Test
    void aReviewWaitsForTheRunningExportOfItsPr() throws Exception {
        h.severityOfW1();
        exportRelease = new CountDownLatch(1);
        Job export = submit(JobType.EXPORT, PR);
        await(exportEntered);

        Job review = submit(JobType.REVIEW, PR);
        Job other = submit(JobType.REVIEW, OTHER);
        await(reviewEntered.get(OTHER.value()));

        // The one AI worker ran the other PR's review, queued later: this PR's was passed over
        assertThat(status(review)).isEqualTo(JobStatus.QUEUED);
        assertThat(reviewEntered.get(PR.value()).getCount()).isEqualTo(1);
        exportRelease.countDown();
        awaitEnded(review, "succeeded");

        assertThat(order)
                .containsSubsequence("export-start 101", "export-end 101", "review-start 101", "review-end 101")
                .containsSubsequence("export-start 101", "review-start 102", "export-end 101");
        assertThat(status(export)).isEqualTo(JobStatus.SUCCEEDED);
        awaitEnded(other, "succeeded");
    }
}
