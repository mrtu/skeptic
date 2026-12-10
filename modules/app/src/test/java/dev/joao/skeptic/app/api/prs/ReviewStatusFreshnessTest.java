package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.job;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.reviewFile;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.sha;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.findings.WorkspaceReviewFiles;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.ReviewStatuses.ReviewStatusJson;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.core.testing.InMemoryRebaseVerdicts;
import dev.joao.skeptic.jobs.Job;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * Freshness per UX §3.2: the reviewed head of the PR's review file against the latest synced head and the rebase
 * verdict stored for that pair, with {@code running} and the primary action beside it.
 */
class ReviewStatusFreshnessTest {

    static final int PR = 4001;
    static final CommitSha REVIEWED = sha('1');
    static final CommitSha HEAD = sha('2');
    static final CommitSha OLDER = sha('0');

    final Map<PrNumber, WorkspaceReviewFiles.Read> files = new HashMap<>();
    final InMemoryRebaseVerdicts verdicts = new InMemoryRebaseVerdicts();

    ReviewStatuses statuses(Optional<RebaseVerdicts> rebase) {
        return new ReviewStatuses(pr -> Optional.ofNullable(files.get(pr)), () -> rebase);
    }

    ReviewStatusJson status(List<Job> jobs) {
        return statuses(Optional.of(verdicts)).status(snapshot(PR, HEAD), jobs);
    }

    void reviewedAt(CommitSha head) {
        files.put(PrNumber.of(PR), reviewFile(PR, head, "Approve"));
    }

    void verdict(CommitSha from, CommitSha to, RebaseResult result, String at) {
        verdicts.record(new RebaseRecord(PrNumber.of(PR), from, to, result, Instant.parse(at)));
    }

    @Test
    void noReviewFileIsNone() {
        ReviewStatusJson s = status(List.of());
        assertThat(s.freshness()).isEqualTo("none");
        assertThat(s.next()).isEqualTo("REVIEW");
        assertThat(s.running()).isFalse();
        assertThat(s.reviewedHead()).isEmpty();
        assertThat(s.verdict()).isEmpty();
        assertThat(s.runs()).isZero();
        assertThat(s.lastRun()).isEmpty();
        assertThat(s.rebase()).isEmpty();
    }

    @Test
    void theReviewedHeadAtTheLatestHeadIsCurrent() {
        reviewedAt(HEAD);
        verdict(REVIEWED, HEAD, RebaseResult.SUBSTANTIVE, "2026-12-02T10:00:00Z");
        ReviewStatusJson s = status(List.of());
        assertThat(s.freshness()).isEqualTo("current");
        assertThat(s.next()).isEqualTo("NONE");
        assertThat(s.reviewedHead()).contains(HEAD.hex());
        assertThat(s.rebase())
                .as("no rebase check applies to the reviewed head itself")
                .isEmpty();
    }

    @Test
    void aRebaseOnlyVerdictForThePairIsRebased() {
        reviewedAt(REVIEWED);
        verdict(REVIEWED, HEAD, RebaseResult.REBASE_ONLY, "2026-12-02T10:00:00Z");
        ReviewStatusJson s = status(List.of());
        assertThat(s.freshness()).isEqualTo("rebased");
        assertThat(s.next()).isEqualTo("CARRY_FORWARD");
        assertThat(s.rebase()).hasValueSatisfying(r -> {
            assertThat(r.from()).isEqualTo(REVIEWED.hex());
            assertThat(r.to()).isEqualTo(HEAD.hex());
            assertThat(r.result()).isEqualTo("REBASE_ONLY");
            assertThat(r.recordedAt()).isEqualTo(Instant.parse("2026-12-02T10:00:00Z"));
        });
    }

    @Test
    void aSubstantiveVerdictIsStale() {
        reviewedAt(REVIEWED);
        verdict(REVIEWED, HEAD, RebaseResult.SUBSTANTIVE, "2026-12-02T10:00:00Z");
        ReviewStatusJson s = status(List.of());
        assertThat(s.freshness()).isEqualTo("stale");
        assertThat(s.next()).isEqualTo("RE_REVIEW");
        assertThat(s.rebase()).hasValueSatisfying(r -> assertThat(r.result()).isEqualTo("SUBSTANTIVE"));
    }

    @Test
    void anUnreachableVerdictIsUnknown() {
        reviewedAt(REVIEWED);
        verdict(REVIEWED, HEAD, RebaseResult.UNREACHABLE, "2026-12-02T10:00:00Z");
        ReviewStatusJson s = status(List.of());
        assertThat(s.freshness()).isEqualTo("unknown");
        assertThat(s.next())
                .as("a sync would only repeat UNREACHABLE (wave UXa review, UX3-2)")
                .isEqualTo("RE_REVIEW");
        assertThat(s.rebase()).hasValueSatisfying(r -> assertThat(r.result()).isEqualTo("UNREACHABLE"));
    }

    @Test
    void movedHeadsWithNoVerdictAreUnknown() {
        reviewedAt(REVIEWED);
        ReviewStatusJson s = status(List.of());
        assertThat(s.freshness()).isEqualTo("unknown");
        assertThat(s.next()).isEqualTo("SYNC");
        assertThat(s.rebase()).isEmpty();
    }

    @Test
    void aVerdictRecordedAgainstAnOlderReviewedHeadIsIgnored() {
        reviewedAt(REVIEWED);
        // the newest verdict for the head was checked against a head the review file no longer names
        verdict(OLDER, HEAD, RebaseResult.REBASE_ONLY, "2026-12-03T10:00:00Z");
        ReviewStatusJson s = status(List.of());
        assertThat(s.freshness()).isEqualTo("unknown");
        assertThat(s.rebase()).isEmpty();
    }

    @Test
    void theVerdictForThePairIsFoundBehindANewerOneAgainstAnotherHead() {
        // UXC-1: REBASE_ONLY for (reviewed → head) is stored, then a sync from another old head records (older →
        // head) later. The status asks for the pair, so the newer verdict does not hide the one it wants
        reviewedAt(REVIEWED);
        verdict(REVIEWED, HEAD, RebaseResult.REBASE_ONLY, "2026-12-02T10:00:00Z");
        verdict(OLDER, HEAD, RebaseResult.SUBSTANTIVE, "2026-12-03T10:00:00Z");
        ReviewStatusJson s = status(List.of());
        assertThat(s.freshness()).isEqualTo("rebased");
        assertThat(s.next()).isEqualTo("CARRY_FORWARD");
        assertThat(s.rebase()).hasValueSatisfying(r -> {
            assertThat(r.from()).isEqualTo(REVIEWED.hex());
            assertThat(r.result()).isEqualTo("REBASE_ONLY");
        });
    }

    @Test
    void aVerdictForAnotherHeadIsIgnored() {
        reviewedAt(REVIEWED);
        verdict(REVIEWED, sha('9'), RebaseResult.REBASE_ONLY, "2026-12-03T10:00:00Z");
        assertThat(status(List.of()).freshness()).isEqualTo("unknown");
    }

    @Test
    void withoutARebaseVerdictsBeanEveryMovedHeadIsUnknown() {
        reviewedAt(REVIEWED);
        verdict(REVIEWED, HEAD, RebaseResult.REBASE_ONLY, "2026-12-02T10:00:00Z");
        ReviewStatusJson s = statuses(Optional.empty()).status(snapshot(PR, HEAD), List.of());
        assertThat(s.freshness()).isEqualTo("unknown");
        assertThat(s.next()).isEqualTo("SYNC");
        assertThat(s.rebase()).isEmpty();

        // the Spring constructor takes the bean through an ObjectProvider, so no bean is no verdict, not a failure
        StaticListableBeanFactory none = new StaticListableBeanFactory();
        ReviewStatuses spring = new ReviewStatuses(
                pr -> Optional.ofNullable(files.get(pr)),
                ReviewStatuses.provided(none.getBeanProvider(RebaseVerdicts.class)));
        assertThat(spring.status(snapshot(PR, HEAD), List.of()).freshness()).isEqualTo("unknown");
    }

    @Test
    void aQueuedOrRunningReviewIsRunningWhateverTheFreshness() {
        reviewedAt(REVIEWED);
        verdict(REVIEWED, HEAD, RebaseResult.SUBSTANTIVE, "2026-12-02T10:00:00Z");
        Job done =
                job(1, JobType.REVIEW).head(REVIEWED).at("2026-12-01T10:00:00Z").build();
        Job queued = job(2, JobType.REVIEW)
                .head(HEAD)
                .status(JobStatus.QUEUED)
                .queuedAt("2026-12-03T10:00:00Z")
                .build();
        ReviewStatusJson s = status(List.of(done, queued));
        assertThat(s.running()).isTrue();
        assertThat(s.freshness()).as("running is independent of freshness").isEqualTo("stale");
        assertThat(s.next()).isEqualTo("VIEW");
        assertThat(s.lastRun()).hasValueSatisfying(r -> {
            assertThat(r.job()).contains(queued.id().value());
            assertThat(r.status()).contains("QUEUED");
        });
        assertThat(s.runs()).isEqualTo(2);
    }

    @Test
    void aRunningCarryForwardIsRunning() {
        reviewedAt(REVIEWED);
        verdict(REVIEWED, HEAD, RebaseResult.REBASE_ONLY, "2026-12-02T10:00:00Z");
        Job carry = job(3, JobType.CARRY_FORWARD)
                .head(HEAD)
                .status(JobStatus.RUNNING)
                .at("2026-12-03T10:00:00Z")
                .build();
        ReviewStatusJson s = status(List.of(carry));
        assertThat(s.running()).isTrue();
        assertThat(s.freshness()).isEqualTo("rebased");
        assertThat(s.next()).isEqualTo("VIEW");
        assertThat(s.lastRun()).hasValueSatisfying(r -> {
            assertThat(r.kind()).isEqualTo("CARRY_FORWARD");
            assertThat(r.status()).contains("RUNNING");
        });
    }

    @Test
    void otherJobsRunningOrReviewsEndedAreNotRunning() {
        reviewedAt(HEAD);
        List<Job> jobs = List.of(
                job(4, JobType.SYNC)
                        .status(JobStatus.RUNNING)
                        .at("2026-12-03T10:00:00Z")
                        .build(),
                job(5, JobType.EXPORT)
                        .status(JobStatus.RUNNING)
                        .at("2026-12-03T10:00:00Z")
                        .build(),
                job(6, JobType.REVIEW)
                        .status(JobStatus.NEEDS_ATTENTION)
                        .at("2026-12-03T10:00:00Z")
                        .build(),
                job(7, JobType.CARRY_FORWARD)
                        .status(JobStatus.FAILED)
                        .at("2026-12-03T10:00:00Z")
                        .build());
        ReviewStatusJson s = status(jobs);
        assertThat(s.running()).isFalse();
        assertThat(s.next()).isEqualTo("NONE");
        assertThat(s.runs())
                .as("export, review and carry forward are runs, sync is not")
                .isEqualTo(3);
    }

    @Test
    void aReviewFileWithoutAFullHeadOrThatCannotBeReadIsUnknown() {
        files.put(
                PrNumber.of(PR),
                new WorkspaceReviewFiles.Read(
                        java.nio.file.Path.of("x.md"),
                        "| Reviewed at head | `abc1234` |\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(status(List.of()).freshness()).isEqualTo("unknown");

        ReviewStatuses throwing = new ReviewStatuses(
                pr -> {
                    throw ApiProblems.conflict("PR has several review files");
                },
                () -> Optional.of(verdicts));
        ReviewStatusJson s = throwing.status(snapshot(PR, HEAD), List.of());
        assertThat(s.freshness()).isEqualTo("unknown");
        assertThat(s.reviewedHead()).isEmpty();
    }

    @Test
    void theStateTableAsAFunction() {
        assertThat(ReviewStatuses.freshness(false, Optional.of(HEAD), HEAD, Optional.empty()))
                .isEqualTo("none");
        assertThat(ReviewStatuses.freshness(true, Optional.empty(), HEAD, Optional.empty()))
                .isEqualTo("unknown");
        assertThat(ReviewStatuses.next("none", false)).isEqualTo("REVIEW");
        assertThat(ReviewStatuses.next("current", false)).isEqualTo("NONE");
        assertThat(ReviewStatuses.next("rebased", false)).isEqualTo("CARRY_FORWARD");
        assertThat(ReviewStatuses.next("stale", false)).isEqualTo("RE_REVIEW");
        assertThat(ReviewStatuses.next("unknown", false)).isEqualTo("SYNC");
        assertThat(ReviewStatuses.next("current", true)).isEqualTo("VIEW");
    }
}
