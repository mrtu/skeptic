package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.job;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.reviewFile;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.sha;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.findings.WorkspaceReviewFiles;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * {@code GET /api/prs} reads the jobs table once for all PRs, however many there are: the status of each PR is built
 * from that one read, its review file and, only where the heads moved, one rebase verdict lookup.
 */
class ReviewStatusReadsTest {

    static final int PRS = 50;

    final ReviewStatusFixtures.CountingQueue queue = new ReviewStatusFixtures.CountingQueue();
    final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    final Map<PrNumber, WorkspaceReviewFiles.Read> files = new HashMap<>();
    final AtomicInteger fileReads = new AtomicInteger();
    final AtomicInteger verdictReads = new AtomicInteger();

    final RebaseVerdicts verdicts = new RebaseVerdicts() {
        @Override
        public void record(RebaseRecord record) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<RebaseRecord> forHead(PrNumber pr, CommitSha head) {
            verdictReads.incrementAndGet();
            return Optional.of(new RebaseRecord(pr, sha('1'), head, RebaseResult.SUBSTANTIVE, Instant.EPOCH));
        }
    };

    /**
     * Wave UXb review, U7-6: the list loaded every finding of every PR, with its anchors and flow, to count them. It
     * reads one grouped count for all of them.
     */
    @Test
    void fiftyPrsAreOneCountOfTheFindings() {
        for (int i = 1; i <= PRS; i++) {
            snapshots.save(snapshot(5000 + i, sha('1')));
        }
        AtomicInteger countReads = new AtomicInteger();
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("counts", (dev.joao.skeptic.findings.FindingCounts) statuses -> {
            countReads.incrementAndGet();
            assertThat(statuses).isEqualTo(PrsController.OPEN);
            return Map.of(
                    PrNumber.of(5001),
                    Map.of(
                            dev.joao.skeptic.core.model.Severity.WARNING,
                            2,
                            dev.joao.skeptic.core.model.Severity.NIT,
                            1));
        });
        PrsController controller = new PrsController(
                snapshots,
                queue,
                beans.getBeanProvider(ReviewRuns.class),
                new PrHeads(snapshots),
                new ReviewStatuses(pr -> Optional.empty(), Optional::empty),
                beans.getBeanProvider(dev.joao.skeptic.findings.FindingCounts.class));

        List<PrsController.PrSummary> list = controller.list("all");

        assertThat(countReads).as("one count for every PR").hasValue(1);
        Map<Integer, PrsController.PrSummary> byNumber = new HashMap<>();
        list.forEach(s -> byNumber.put(s.number(), s));
        assertThat(byNumber.get(5001).findingCounts()).isEqualTo(Map.of("WARNING", 2, "NIT", 1));
        assertThat(byNumber.get(5002).findingCounts()).isEmpty();
        assertThat(controller.get("5001").findingCounts()).isEqualTo(Map.of("WARNING", 2, "NIT", 1));
    }

    @Test
    void fiftyPrsAreOneReadOfTheJobs() {
        for (int i = 1; i <= PRS; i++) {
            int n = 5000 + i;
            // even PRs reviewed at their head, odd ones at an older head
            CommitSha head = i % 2 == 0 ? sha('1') : sha('2');
            snapshots.save(snapshot(n, head));
            files.put(PrNumber.of(n), reviewFile(n, sha('1'), "Approve"));
            queue.jobs.add(job(i, JobType.REVIEW)
                    .pr(n)
                    .head(sha('1'))
                    .at("2026-12-01T10:00:00Z")
                    .build());
            queue.jobs.add(
                    job(1000 + i, JobType.SYNC).pr(n).at("2026-12-02T10:00:00Z").build());
        }
        queue.jobs.add(job(9999, JobType.REVIEW)
                .pr(5002)
                .status(JobStatus.RUNNING)
                .at("2026-12-03T10:00:00Z")
                .build());
        ReviewStatuses statuses = new ReviewStatuses(
                pr -> {
                    fileReads.incrementAndGet();
                    return Optional.ofNullable(files.get(pr));
                },
                () -> Optional.of(verdicts));
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        PrsController controller = new PrsController(
                snapshots, queue, beans.getBeanProvider(ReviewRuns.class), new PrHeads(snapshots), statuses);

        List<PrsController.PrSummary> list = controller.list("all");

        assertThat(list).hasSize(PRS);
        assertThat(queue.reads).as("one read of the jobs for every PR").hasValue(1);
        assertThat(fileReads).as("each PR's own review file").hasValue(PRS);
        assertThat(verdictReads).as("a verdict only where the head moved").hasValue(PRS / 2);
        Map<Integer, PrsController.PrSummary> byNumber = new HashMap<>();
        list.forEach(s -> byNumber.put(s.number(), s));
        assertThat(byNumber.get(5002).review().freshness()).isEqualTo("current");
        assertThat(byNumber.get(5002).review().running()).isTrue();
        assertThat(byNumber.get(5002).review().runs()).isEqualTo(2);
        assertThat(byNumber.get(5002).reviewState()).isEqualTo("running");
        assertThat(byNumber.get(5001).review().freshness()).isEqualTo("stale");
        assertThat(byNumber.get(5001).review().runs()).isEqualTo(1);
        assertThat(byNumber.get(5001).reviewedHead()).contains(sha('1').hex());
        assertThat(byNumber.get(5001).reviewState())
                .as("the latest job, a sync")
                .isEqualTo("none");
        assertThat(byNumber.get(5001).updatedAt()).isEqualTo(Instant.parse("2026-12-02T10:00:00Z"));

        // the detail and the history read the PR's own jobs once each
        queue.reads.set(0);
        controller.get("5002");
        assertThat(queue.reads)
                .as("the PR's jobs, and its newest review for the file path")
                .hasValueLessThanOrEqualTo(2);
        queue.reads.set(0);
        assertThat(controller.reviews("5002")).hasSize(2);
        assertThat(queue.reads).hasValue(1);
    }

    /**
     * Wave UXa review, UX3-6: each PR listed the whole reviews directory again. A list reads it once, and the run
     * events of every PR's jobs in one read.
     */
    @Test
    void fiftyPrsAreOneListingOfTheReviewsDirectoryAndOneReadOfTheEvents() {
        AtomicInteger listings = new AtomicInteger();
        AtomicInteger eventReads = new AtomicInteger();
        for (int i = 1; i <= PRS; i++) {
            int n = 6000 + i;
            snapshots.save(snapshot(n, sha('1')));
            files.put(PrNumber.of(n), reviewFile(n, sha('1'), "Approve"));
            queue.jobs.add(job(i, JobType.REVIEW)
                    .pr(n)
                    .head(sha('1'))
                    .at("2026-12-01T10:00:00Z")
                    .build());
        }
        ReviewStatuses statuses = new ReviewStatuses(
                () -> {
                    listings.incrementAndGet();
                    return pr -> Optional.ofNullable(files.get(pr));
                },
                () -> Optional.of(verdicts),
                new ReviewStatuses.Sources(
                        jobs -> {
                            eventReads.incrementAndGet();
                            return Map.of();
                        },
                        job -> Optional.empty(),
                        pr -> Optional.empty(),
                        (pr, file) -> Optional.empty()));
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        PrsController controller = new PrsController(
                snapshots, queue, beans.getBeanProvider(ReviewRuns.class), new PrHeads(snapshots), statuses);

        assertThat(controller.list("all")).hasSize(PRS);
        assertThat(listings).hasValue(1);
        assertThat(eventReads).hasValue(1);
    }
}
