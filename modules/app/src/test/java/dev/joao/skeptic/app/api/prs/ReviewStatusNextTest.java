package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.job;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.sha;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.findings.WorkspaceReviewFiles;
import dev.joao.skeptic.app.api.prs.ReviewStatuses.ReviewStatusJson;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.testing.InMemoryRebaseVerdicts;
import dev.joao.skeptic.jobs.Job;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/**
 * Wave UXa review, UX3-1 to UX3-3: the next action never leads to a refusal or a sync that changes nothing, the
 * verdict survives a head the file does not give in full, and a run is one row with the entry it wrote.
 */
class ReviewStatusNextTest {

    static final int PR = 4701;
    static final CommitSha REVIEWED = sha('1');
    static final CommitSha HEAD = sha('2');

    final InMemoryRebaseVerdicts verdicts = new InMemoryRebaseVerdicts();

    static WorkspaceReviewFiles.Read file(String reviewedAtHead, String verdict, String... logHeadings) {
        StringBuilder text = new StringBuilder(String.join(
                "\n",
                "# PR #" + PR + " Review - Next",
                "",
                "| Review metadata | |",
                "|---|---|",
                "| PR | [#" + PR + "](https://github.com/example/repo/pull/" + PR + ") |",
                "| Reviewed at head | `" + reviewedAtHead + "` |",
                "| Base SHA | `" + "3".repeat(40) + "` |",
                "| Review performed | 2026-12-01 |",
                "| Skill version | 2026-09-09 |",
                "| Verdict | " + verdict + " |",
                "",
                "## Summary",
                "",
                "Fine.",
                "",
                "## Review log",
                ""));
        for (String heading : logHeadings) {
            text.append("\n").append(heading).append("\n\nA pass.\n");
        }
        text.append("\n## Verdict\n\n**").append(verdict).append(".**\n");
        return new WorkspaceReviewFiles.Read(
                Path.of("NO-ISSUE_pr_" + PR + "_review.md"), text.toString().getBytes(StandardCharsets.UTF_8));
    }

    ReviewStatusJson status(WorkspaceReviewFiles.Read read, List<Job> jobs, ReviewStatuses.Sources sources) {
        return new ReviewStatuses(pr -> Optional.of(read), () -> Optional.of(verdicts), sources)
                .status(snapshot(PR, HEAD), jobs);
    }

    void verdict(RebaseResult result) {
        verdicts.record(
                new RebaseRecord(PrNumber.of(PR), REVIEWED, HEAD, result, Instant.parse("2026-12-02T10:00:00Z")));
    }

    @Test
    void aShortReviewedAtHeadKeepsTheVerdictAndAsksForAReReviewNotASync() {
        ReviewStatusJson s = status(file("abc1234", "Request Changes"), List.of(), ReviewStatuses.Sources.NONE);

        assertThat(s.freshness()).isEqualTo("unknown");
        assertThat(s.reviewedHead()).isEmpty();
        assertThat(s.verdict())
                .as("the Verdict row, whatever the head row holds")
                .hasValueSatisfying(v -> assertThat(v.kind()).isEqualTo("REQUEST_CHANGES"));
        assertThat(s.next())
                .as("no sync records anything for a file without a full head")
                .isEqualTo("RE_REVIEW");
    }

    @Test
    void anUnreachableRebaseCheckAsksForAReReviewAndNoVerdictYetForASync() {
        WorkspaceReviewFiles.Read read = file(REVIEWED.hex(), "Approve");
        assertThat(status(read, List.of(), ReviewStatuses.Sources.NONE).next())
                .as("no verdict for the pair yet: a sync records one")
                .isEqualTo("SYNC");

        verdict(RebaseResult.UNREACHABLE);
        ReviewStatusJson s = status(read, List.of(), ReviewStatuses.Sources.NONE);
        assertThat(s.freshness()).isEqualTo("unknown");
        assertThat(s.next()).as("another sync would only repeat UNREACHABLE").isEqualTo("RE_REVIEW");
    }

    @Test
    void aStoppedReviewThatCanResumeIsShownRatherThanCarriedOrReviewedAgain() {
        verdict(RebaseResult.REBASE_ONLY);
        Job stopped = job(7, JobType.REVIEW)
                .pr(PR)
                .head(HEAD)
                .status(JobStatus.BUDGET_EXCEEDED)
                .at("2026-12-03T10:00:00Z")
                .build();
        ReviewStatuses.Sources resumable = new ReviewStatuses.Sources(
                jobs -> Map.of(),
                job -> Optional.empty(),
                pr -> Optional.of(stopped.id()),
                (pr, f) -> Optional.empty());

        ReviewStatusJson s = status(file(REVIEWED.hex(), "Approve"), List.of(stopped), resumable);

        assertThat(s.freshness()).isEqualTo("rebased");
        assertThat(s.next()).as("the carry forward is refused REVIEW_RESUMABLE").isEqualTo("VIEW");
        assertThat(s.resumeJob()).contains(stopped.id().value());

        ReviewStatusJson none = status(file(REVIEWED.hex(), "Approve"), List.of(stopped), ReviewStatuses.Sources.NONE);
        assertThat(none.next()).as("one the cleanup removed can't resume").isEqualTo("CARRY_FORWARD");
        assertThat(none.resumeJob()).isEmpty();

        Job later = job(8, JobType.REVIEW)
                .pr(PR)
                .head(HEAD)
                .at("2026-12-04T10:00:00Z")
                .build();
        assertThat(status(file(REVIEWED.hex(), "Approve"), List.of(stopped, later), resumable)
                        .resumeJob())
                .as("a newer review supersedes the stopped one")
                .isEmpty();
    }

    @Test
    void aRebasedReviewWhoseFileFailsTheLinterIsNotOfferedACarryForward() {
        verdict(RebaseResult.REBASE_ONLY);
        ReviewStatuses.Sources failing = new ReviewStatuses.Sources(
                jobs -> Map.of(), job -> Optional.empty(), pr -> Optional.empty(), (pr, f) -> Optional.of(true));

        ReviewStatusJson s = status(file(REVIEWED.hex(), "Approve"), List.of(), failing);

        assertThat(s.next()).isEqualTo("VIEW");
        assertThat(s.failsLint()).contains(true);
        ReviewStatuses.Sources passing = new ReviewStatuses.Sources(
                jobs -> Map.of(), job -> Optional.empty(), pr -> Optional.empty(), (pr, f) -> Optional.of(false));
        ReviewStatusJson ok = status(file(REVIEWED.hex(), "Approve"), List.of(), passing);
        assertThat(ok.next()).isEqualTo("CARRY_FORWARD");
        assertThat(ok.failsLint()).isEmpty();
    }

    @Test
    void aReviewQueuedWithoutAHeadIsOneRunThroughTheHeadItsRunRecorded() {
        Job headless = job(1, JobType.REVIEW)
                .pr(PR)
                .head("")
                .at("2026-12-01T09:00:00Z")
                .build();
        WorkspaceReviewFiles.Read read = file(
                HEAD.hex(),
                "Approve",
                "### 2026-12-01 - initial review @ `" + HEAD.hex().substring(0, 10) + "` (skill 2026-09-09) - Approve");
        ReviewStatuses.Sources runs = new ReviewStatuses.Sources(
                jobs -> Map.of(),
                job -> job.equals(headless.id()) ? Optional.of(HEAD.hex()) : Optional.empty(),
                pr -> Optional.empty(),
                (pr, f) -> Optional.empty());

        ReviewStatusJson s = status(read, List.of(headless), runs);

        assertThat(s.runs()).isEqualTo(1);
        assertThat(s.lastRun()).hasValueSatisfying(r -> {
            assertThat(r.source()).isEqualTo("SKEPTIC");
            assertThat(r.kind()).isEqualTo("INITIAL");
            assertThat(r.head()).contains(HEAD.hex());
            assertThat(r.verdict()).isPresent();
        });
    }

    @Test
    void theEntriesARunRecordedAreReadFromItsEvents() {
        Job review = job(1, JobType.REVIEW)
                .pr(PR)
                .head(HEAD)
                .at("2026-12-05T09:00:00Z")
                .build();
        WorkspaceReviewFiles.Read read = file(
                HEAD.hex(),
                "Approve",
                "### 2026-12-05 - re-review @ `" + HEAD.hex().substring(0, 7) + "` (skill 2026-09-09) - Approve",
                "### 2026-12-05 - re-review @ `" + HEAD.hex().substring(0, 7) + "` (skill 2026-09-09) - Comment",
                "### 2026-12-01 - initial review @ `" + REVIEWED.hex().substring(0, 7) + "` (skill 2026-09-09) - Hold");
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("date", "2026-12-05");
        detail.put("kind", "re-review");
        detail.put("sha", HEAD.hex().substring(0, 7));
        detail.put("position", 3L);
        JobEvent wrote = new JobEvent(
                review.id(),
                5,
                Instant.parse("2026-12-05T09:30:00Z"),
                ReviewHistory.LOG_ENTRY_EVENT,
                "wrote its entry",
                OptionalLong.empty(),
                Optional.of(detail));
        Map<JobId, List<JobEvent>> events = Map.of(review.id(), List.of(wrote));
        ReviewStatuses.Sources sources = new ReviewStatuses.Sources(
                jobs -> events, job -> Optional.empty(), pr -> Optional.empty(), (pr, f) -> Optional.empty());

        ReviewStatusJson s = status(read, List.of(review), sources);

        assertThat(s.lastRun()).hasValueSatisfying(r -> {
            assertThat(r.source()).isEqualTo("SKEPTIC");
            assertThat(r.verdict())
                    .as("the third entry from the oldest, not the oldest that fits")
                    .hasValueSatisfying(v -> assertThat(v.text()).isEqualTo("Approve"));
        });
        assertThat(ReviewStatuses.heading(wrote))
                .hasValueSatisfying(h -> assertThat(h.position()).contains(3));
    }

    private static JobEvent logEntryEvent(String summary) {
        return new JobEvent(
                JobId.of("01JF0000000000000000000009"),
                1,
                Instant.parse("2026-12-05T09:30:00Z"),
                ReviewHistory.LOG_ENTRY_EVENT,
                summary,
                OptionalLong.empty());
    }

    @Test
    void theHeadingIsReadFromTheSummaryTheHandlersWrite() {
        // FIX-27: the workflows' handlers carry the heading in the summary, since JobEvent.detail is a trace step
        assertThat(ReviewStatuses.heading(logEntryEvent("2026-12-05 re-review @ 2222222, entry 3 of the log")))
                .contains(new ReviewHistory.Heading(
                        LocalDate.parse("2026-12-05"), "re-review", "2222222", Optional.of(3)));
        assertThat(ReviewStatuses.heading(
                        logEntryEvent("2026-12-05 human pass @ 1111111, entry 9 of the log @ abc, entry 2 of the log")))
                .as("a kind holding the format splits at the last @, as the writer's hex-only sha guarantees")
                .hasValueSatisfying(h -> {
                    assertThat(h.kind()).isEqualTo("human pass @ 1111111, entry 9 of the log");
                    assertThat(h.sha()).isEqualTo("abc");
                    assertThat(h.position()).contains(2);
                });
        assertThat(ReviewStatuses.heading(logEntryEvent("wrote its entry"))).isEmpty();
        assertThat(ReviewStatuses.heading(logEntryEvent("2026-13-45 re-review @ 2222222, entry 3 of the log")))
                .isEmpty();
        assertThat(ReviewStatuses.heading(logEntryEvent("2026-12-05 re-review @ 2222222, entry 0 of the log")))
                .hasValueSatisfying(h -> assertThat(h.position()).isEmpty());
    }
}
