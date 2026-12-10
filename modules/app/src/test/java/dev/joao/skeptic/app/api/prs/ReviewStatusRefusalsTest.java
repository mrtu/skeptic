package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.job;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.sha;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.findings.ReviewFileLint;
import dev.joao.skeptic.app.api.findings.WorkspaceReviewFiles;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.ReviewStatuses.ReviewStatusJson;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.testing.InMemoryRebaseVerdicts;
import dev.joao.skeptic.findings.export.ExportRequest;
import dev.joao.skeptic.findings.export.ExportResult;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * Wave UXb review, U9-2, F25-3 to F25-5 and the smaller status items: the status never offers an action the handlers
 * refuse, and its last run is the last review, not an export.
 */
class ReviewStatusRefusalsTest {

    static final int PR = 4801;
    static final CommitSha REVIEWED = sha('1');
    static final CommitSha HEAD = sha('2');
    static final CommitSha BASE = sha('3');

    final InMemoryRebaseVerdicts verdicts = new InMemoryRebaseVerdicts();

    static WorkspaceReviewFiles.Read file(String baseSha) {
        String text = String.join(
                "\n",
                "# PR #" + PR + " Review - Refusals",
                "",
                "| Review metadata | |",
                "|---|---|",
                "| PR | [#" + PR + "](https://github.com/example/repo/pull/" + PR + ") |",
                "| Reviewed at head | `" + REVIEWED.hex() + "` |",
                "| Base SHA | `" + baseSha + "` |",
                "| Review performed | 2026-12-01 |",
                "| Skill version | 2026-09-09 |",
                "| Verdict | Approve |",
                "",
                "## Summary",
                "",
                "Fine.",
                "",
                "## Verdict",
                "",
                "**Approve.**",
                "");
        return new WorkspaceReviewFiles.Read(
                Path.of("NO-ISSUE_pr_" + PR + "_review.md"), text.getBytes(StandardCharsets.UTF_8));
    }

    ReviewStatusJson status(WorkspaceReviewFiles.Read read, List<Job> jobs, ReviewStatuses.Sources sources) {
        return new ReviewStatuses(pr -> Optional.of(read), () -> Optional.of(verdicts), sources)
                .status(snapshot(PR, HEAD), jobs);
    }

    void verdict(RebaseResult result, Optional<CommitSha> base) {
        verdicts.record(
                new RebaseRecord(PrNumber.of(PR), REVIEWED, HEAD, result, Instant.parse("2026-12-02T10:00:00Z"), base));
    }

    /** U9-2: after an export the "last run" was the export, with no model, effort or trace. */
    @Test
    void theLastRunIsTheNewestReviewOrCarryNotAnExport() {
        Job review = job(1, JobType.REVIEW)
                .pr(PR)
                .head(REVIEWED)
                .status(JobStatus.SUCCEEDED)
                .model("opus", "high")
                .at("2026-12-01T10:00:00Z")
                .build();
        Job export = job(2, JobType.EXPORT)
                .pr(PR)
                .head(REVIEWED)
                .status(JobStatus.SUCCEEDED)
                .at("2026-12-02T10:00:00Z")
                .build();

        ReviewStatusJson s = status(file(BASE.hex()), List.of(review, export), ReviewStatuses.Sources.NONE);

        assertThat(s.runs()).isEqualTo(2);
        assertThat(s.lastRun()).hasValueSatisfying(r -> {
            assertThat(r.job()).contains(review.id().value());
            assertThat(r.model()).contains("opus");
        });

        Job carry = job(3, JobType.CARRY_FORWARD)
                .pr(PR)
                .head(HEAD)
                .status(JobStatus.SUCCEEDED)
                .at("2026-12-03T10:00:00Z")
                .build();
        assertThat(status(file(BASE.hex()), List.of(review, export, carry), ReviewStatuses.Sources.NONE)
                        .lastRun())
                .hasValueSatisfying(r -> assertThat(r.job()).contains(carry.id().value()));
    }

    /** F25-3: a stopped review behind a newer one cancelled before it started was not named, and a carry refused. */
    @Test
    void aResumableReviewBehindANewerOneThatNeverStartedIsNamed() {
        verdict(RebaseResult.REBASE_ONLY, Optional.of(BASE));
        Job stopped = job(7, JobType.REVIEW)
                .pr(PR)
                .head(HEAD)
                .status(JobStatus.BUDGET_EXCEEDED)
                .at("2026-12-03T10:00:00Z")
                .build();
        Job cancelled = job(8, JobType.REVIEW)
                .pr(PR)
                .head(HEAD)
                .status(JobStatus.CANCELLED)
                .queuedAt("2026-12-04T10:00:00Z")
                .build();
        ReviewStatuses.Sources resumable = new ReviewStatuses.Sources(
                jobs -> Map.of(),
                job -> Optional.empty(),
                pr -> Optional.of(stopped.id()),
                (pr, f) -> Optional.empty());

        ReviewStatusJson s = status(file(BASE.hex()), List.of(stopped, cancelled), resumable);

        assertThat(s.resumeJob()).contains(stopped.id().value());
        assertThat(s.next()).as("the carry forward is refused REVIEW_RESUMABLE").isEqualTo("VIEW");
    }

    /** F25-4: a file whose Base SHA is missing or short asked for a sync for ever: sync records no verdict for it. */
    @Test
    void aFileWithoutAFullBaseShaAsksForAReReviewNotASync() {
        assertThat(status(file(BASE.hex()), List.of(), ReviewStatuses.Sources.NONE)
                        .next())
                .as("a full base: a sync records a verdict")
                .isEqualTo("SYNC");
        ReviewStatusJson s = status(file("abc1234"), List.of(), ReviewStatuses.Sources.NONE);
        assertThat(s.freshness()).isEqualTo("unknown");
        assertThat(s.next()).isEqualTo("RE_REVIEW");
    }

    /** Smaller: a verdict checked against another base than the file's was offered a carry the handler refuses. */
    @Test
    void aVerdictAgainstAnotherBaseIsNoVerdictForTheFile() {
        verdict(RebaseResult.REBASE_ONLY, Optional.of(sha('4')));

        ReviewStatusJson s = status(file(BASE.hex()), List.of(), ReviewStatuses.Sources.NONE);

        assertThat(s.next()).isEqualTo("SYNC");
        assertThat(s.freshness()).isEqualTo("unknown");
        assertThat(s.rebase()).isEmpty();

        verdict(RebaseResult.REBASE_ONLY, Optional.empty());
        assertThat(status(file(BASE.hex()), List.of(), ReviewStatuses.Sources.NONE)
                        .next())
                .as("a verdict recorded before bases were kept is taken, as the carry takes it")
                .isEqualTo("CARRY_FORWARD");
    }

    /** Smaller: several review files were offered a re-review, which the review refuses. */
    @Test
    void aReviewFileThatCannotBeReadIsViewedNotReviewed() {
        ReviewStatusJson s = new ReviewStatuses(
                        pr -> {
                            throw ApiProblems.conflict("PR " + PR + " has several review files");
                        },
                        () -> Optional.of(verdicts),
                        ReviewStatuses.Sources.NONE)
                .status(snapshot(PR, HEAD), List.of());

        assertThat(s.freshness()).isEqualTo("unknown");
        assertThat(s.next()).isEqualTo("VIEW");
        assertThat(s.fileUnreadable()).contains(true);
    }

    /** Answers a lint failure, and counts the runs. */
    static final class Failing implements Exporter {
        final AtomicInteger runs = new AtomicInteger();

        @Override
        public ExportResult export(ExportRequest request) {
            throw new AssertionError("no export here");
        }

        @Override
        public Optional<ExportResult.Exported> recover(ExportRequest request) {
            throw new AssertionError("no export here");
        }

        @Override
        public Optional<ExportResult> refusal(PrNumber pr, Path reviewFile) {
            runs.incrementAndGet();
            return Optional.of(new ExportResult.ReadOnly(List.of(LintViolation.of("R004", "a bad date"))));
        }
    }

    /**
     * F25-5: {@code failsLint} came from the linter's cache only, so after a restart a rebased file that fails the
     * linter was offered a carry that ends FILE_FAILS_LINT. A rebased file is linted when no verdict is kept, once per
     * content.
     */
    @Test
    void aRebasedFileIsLintedWhenNoVerdictIsKept() {
        verdict(RebaseResult.REBASE_ONLY, Optional.of(BASE));
        WorkspaceReviewFiles.Read read = file(BASE.hex());
        Failing exporter = new Failing();
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("lint", new ReviewFileLint(exporter, () -> "v1", path -> read.bytes()));
        ReviewStatuses.Sources sources = new ReviewStatuses.Sources(
                jobs -> Map.of(),
                job -> Optional.empty(),
                pr -> Optional.empty(),
                ReviewStatuses.lintVerdict(beans.getBeanProvider(ReviewFileLint.class)));

        ReviewStatusJson s = status(read, List.of(), sources);
        ReviewStatusJson again = status(read, List.of(), sources);

        assertThat(s.next()).isEqualTo("VIEW");
        assertThat(s.failsLint()).contains(true);
        assertThat(again.failsLint()).contains(true);
        assertThat(exporter.runs).as("linted once for the content").hasValue(1);
        assertThat(status(file("abc1234"), List.of(), sources).failsLint())
                .as("only a rebased review is linted")
                .isEmpty();
        assertThat(exporter.runs).hasValue(1);
    }
}
