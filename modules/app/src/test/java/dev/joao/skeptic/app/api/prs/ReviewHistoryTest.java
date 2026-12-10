package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.fixture;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.job;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.sha;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.findings.WorkspaceReviewFiles;
import dev.joao.skeptic.app.api.prs.ReviewHistory.ReviewRunJson;
import dev.joao.skeptic.app.api.prs.ReviewHistory.VerdictJson;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.reviewfile.LogEntry;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The review history (P1): Skeptic's REVIEW, EXPORT and CARRY_FORWARD jobs merged with the review file's Review log,
 * newest first, a job and the entry it wrote as one row. {@code fixtures/app/review-status/history.md} has an initial
 * review at {@code 1111111111} (12-01), a re-review at {@code 2222222} (12-02), a severity change and a human pass at
 * {@code 3333333333} (12-03).
 */
class ReviewHistoryTest {

    static final List<LogEntry> LOG =
            WorkspaceReviewFiles.view(fixture("history.md")).orElseThrow().logEntries();

    static List<String> summary(List<ReviewRunJson> rows) {
        return rows.stream()
                .map(r -> r.kind() + " " + r.source() + " " + r.date() + " "
                        + r.head().orElse("-") + " "
                        + r.job().map(j -> j.substring(22)).orElse("-"))
                .toList();
    }

    @Test
    void theFixtureLogHasItsFourEntries() {
        assertThat(LOG)
                .extracting(LogEntry::kind)
                .containsExactly("human pass", "severity change", "re-review", "initial review");
    }

    @Test
    void logOnlyListsEachReviewPassAsAFileLogRow() {
        List<ReviewRunJson> rows = ReviewHistory.rows(List.of(), LOG);
        assertThat(summary(rows))
                .as("the severity change is no review pass")
                .containsExactly(
                        "HUMAN_PASS FILE_LOG 2026-12-03 3333333333 -",
                        "RE_REVIEW FILE_LOG 2026-12-02 2222222 -",
                        "INITIAL FILE_LOG 2026-12-01 1111111111 -");
        assertThat(rows.get(0).verdict()).contains(new VerdictJson("Request Changes", "REQUEST_CHANGES"));
        assertThat(rows.get(2).verdict()).contains(new VerdictJson("Approve", "APPROVE"));
        assertThat(rows.get(0).findings()).contains(Map.of("BLOCKER", 1, "WARNING", 1));
        assertThat(rows.get(1).findings()).contains(Map.of("WARNING", 1, "SUGGESTION", 1));
        assertThat(rows.get(2).findings()).contains(Map.of("BLOCKER", 1, "WARNING", 1, "SUGGESTION", 1));
        assertThat(rows).allSatisfy(r -> {
            assertThat(r.job()).isEmpty();
            assertThat(r.status()).isEmpty();
            assertThat(r.model()).isEmpty();
            assertThat(r.costUsd()).isEmpty();
            assertThat(r.context()).isEmpty();
        });
    }

    @Test
    void jobsOnlyListEveryRunNewestFirstWithTheirFields() {
        Job failed = job(1, JobType.REVIEW)
                .head(sha('1'))
                .status(JobStatus.FAILED)
                .at("2026-12-01T08:00:00Z")
                .build();
        Job first = job(2, JobType.REVIEW)
                .head(sha('1'))
                .model("opus", "high")
                .cost("4.10", 44)
                .params("{\"context\":\"Check the DAO first.\"}")
                .at("2026-12-01T09:00:00Z")
                .build();
        Job export =
                job(3, JobType.EXPORT).head(sha('1')).at("2026-12-02T09:00:00Z").build();
        Job second =
                job(4, JobType.REVIEW).head(sha('2')).at("2026-12-03T09:00:00Z").build();
        Job carry = job(5, JobType.CARRY_FORWARD)
                .head(sha('3'))
                .status(JobStatus.RUNNING)
                .at("2026-12-04T09:00:00Z")
                .build();
        Job sync = job(6, JobType.SYNC).at("2026-12-05T09:00:00Z").build();

        List<ReviewRunJson> rows = ReviewHistory.rows(List.of(sync, export, carry, first, second, failed), List.of());
        assertThat(summary(rows))
                .containsExactly(
                        "CARRY_FORWARD SKEPTIC 2026-12-04T09:00:00Z " + sha('3').hex() + " 0005",
                        "RE_REVIEW SKEPTIC 2026-12-03T09:00:00Z " + sha('2').hex() + " 0004",
                        "HUMAN_PASS SKEPTIC 2026-12-02T09:00:00Z " + sha('1').hex() + " 0003",
                        "INITIAL SKEPTIC 2026-12-01T09:00:00Z " + sha('1').hex() + " 0002",
                        "INITIAL SKEPTIC 2026-12-01T08:00:00Z " + sha('1').hex() + " 0001");
        ReviewRunJson initial = rows.get(3);
        assertThat(initial.status()).contains("SUCCEEDED");
        assertThat(initial.model()).contains("opus");
        assertThat(initial.effort()).contains("high");
        assertThat(initial.costUsd()).contains(new BigDecimal("4.10"));
        assertThat(initial.turns()).contains(44);
        assertThat(initial.context()).contains("Check the DAO first.");
        assertThat(initial.verdict()).as("no log entry says").isEmpty();
        assertThat(initial.findings()).isEmpty();
        assertThat(rows.get(0).status()).contains("RUNNING");
        assertThat(rows.get(4).status()).contains("FAILED");
    }

    @Test
    void aJobAndTheEntryItWroteAreOneRow() {
        Job initial = job(1, JobType.REVIEW)
                .head(sha('1'))
                .model("opus", "high")
                .at("2026-12-01T09:00:00Z")
                .build();
        Job reReview =
                job(2, JobType.REVIEW).head(sha('2')).at("2026-12-02T23:30:00Z").build();
        Job export =
                job(3, JobType.EXPORT).head(sha('9')).at("2026-12-03T09:00:00Z").build();

        List<ReviewRunJson> rows = ReviewHistory.rows(List.of(export, initial, reReview), LOG);
        assertThat(summary(rows))
                .containsExactly(
                        "HUMAN_PASS SKEPTIC 2026-12-03T09:00:00Z " + sha('9').hex() + " 0003",
                        "RE_REVIEW SKEPTIC 2026-12-02T23:30:00Z " + sha('2').hex() + " 0002",
                        "INITIAL SKEPTIC 2026-12-01T09:00:00Z " + sha('1').hex() + " 0001");
        assertThat(rows.get(0).verdict()).contains(new VerdictJson("Request Changes", "REQUEST_CHANGES"));
        assertThat(rows.get(0).findings()).contains(Map.of("BLOCKER", 1, "WARNING", 1));
        assertThat(rows.get(2).verdict()).contains(new VerdictJson("Approve", "APPROVE"));
        assertThat(rows.get(2).model()).contains("opus");
    }

    @Test
    void entriesNoJobWroteStayFileLogRowsBetweenTheJobs() {
        Job reReview =
                job(2, JobType.REVIEW).head(sha('2')).at("2026-12-02T09:00:00Z").build();
        List<ReviewRunJson> rows = ReviewHistory.rows(List.of(reReview), LOG);
        assertThat(summary(rows))
                .containsExactly(
                        "HUMAN_PASS FILE_LOG 2026-12-03 3333333333 -",
                        "RE_REVIEW SKEPTIC 2026-12-02T09:00:00Z " + sha('2').hex() + " 0002",
                        "INITIAL FILE_LOG 2026-12-01 1111111111 -");
    }

    @Test
    void aJobPairsOnlyWithAnEntryOfItsKindHeadAndDay() {
        // another head, two days late, failed, and a review where only a human pass fits: none wrote an entry
        Job otherHead =
                job(1, JobType.REVIEW).head(sha('7')).at("2026-12-01T09:00:00Z").build();
        Job late =
                job(2, JobType.REVIEW).head(sha('2')).at("2026-12-04T09:00:00Z").build();
        Job failed = job(3, JobType.REVIEW)
                .head(sha('1'))
                .status(JobStatus.NEEDS_ATTENTION)
                .at("2026-12-01T10:00:00Z")
                .build();
        Job reviewAtPassHead =
                job(4, JobType.REVIEW).head(sha('3')).at("2026-12-03T09:00:00Z").build();
        List<ReviewRunJson> rows = ReviewHistory.rows(List.of(otherHead, late, failed, reviewAtPassHead), LOG);
        assertThat(rows).filteredOn(r -> r.source().equals("FILE_LOG")).hasSize(3);
        assertThat(rows)
                .filteredOn(r -> r.source().equals("SKEPTIC"))
                .allSatisfy(r -> assertThat(r.verdict()).isEmpty());
        assertThat(rows).hasSize(7);
    }

    @Test
    void sameDayLogEntriesComeAfterJobsAndRepeatedRunsPairInOrder() {
        List<LogEntry> twice = List.of(
                new LogEntry(
                        java.time.LocalDate.parse("2026-12-05"),
                        "re-review",
                        "5555555",
                        LOG.get(0).skillVersion(),
                        "Comment",
                        List.of()),
                new LogEntry(
                        java.time.LocalDate.parse("2026-12-05"),
                        "re-review",
                        "5555555",
                        LOG.get(0).skillVersion(),
                        "Approve",
                        List.of()),
                new LogEntry(
                        java.time.LocalDate.parse("2026-12-05"),
                        "initial review",
                        "6666666",
                        LOG.get(0).skillVersion(),
                        "Hold",
                        List.of()));
        Job a = job(1, JobType.REVIEW).head(sha('5')).at("2026-12-05T09:00:00Z").build();
        Job b = job(2, JobType.REVIEW).head(sha('5')).at("2026-12-05T11:00:00Z").build();
        List<ReviewRunJson> rows = ReviewHistory.rows(List.of(b, a), twice);
        assertThat(summary(rows))
                .containsExactly(
                        "RE_REVIEW SKEPTIC 2026-12-05T11:00:00Z " + sha('5').hex() + " 0002",
                        "RE_REVIEW SKEPTIC 2026-12-05T09:00:00Z " + sha('5').hex() + " 0001",
                        "INITIAL FILE_LOG 2026-12-05 6666666 -");
        assertThat(rows.get(0).verdict())
                .as("the newer job wrote the newer entry")
                .hasValueSatisfying(v -> assertThat(v.text()).isEqualTo("Comment"));
        assertThat(rows.get(1).verdict())
                .hasValueSatisfying(v -> assertThat(v.text()).isEqualTo("Approve"));
    }

    @Test
    void aHumanPassPrefersTheEntryNamingItsHeadAndACarryForwardKeepsItsKind() {
        java.time.LocalDate day = java.time.LocalDate.parse("2026-12-07");
        java.time.LocalDate skill = LOG.get(0).skillVersion();
        List<LogEntry> passes = List.of(
                new LogEntry(day, "human pass", "9999999", skill, "Approve", List.of()),
                new LogEntry(day, "human pass", "8888888", skill, "Comment", List.of()));
        Job export =
                job(1, JobType.EXPORT).head(sha('9')).at("2026-12-07T09:00:00Z").build();
        List<ReviewRunJson> rows = ReviewHistory.rows(List.of(export), passes);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).job()).contains(export.id().value());
        assertThat(rows.get(0).verdict())
                .as("the entry at its head, not the older one")
                .hasValueSatisfying(v -> assertThat(v.text()).isEqualTo("Approve"));

        Job carry = job(2, JobType.CARRY_FORWARD)
                .head(sha('8'))
                .at("2026-12-07T09:00:00Z")
                .build();
        List<ReviewRunJson> carried = ReviewHistory.rows(List.of(carry), passes.subList(1, 2));
        assertThat(carried).hasSize(1);
        assertThat(carried.get(0).kind()).isEqualTo("CARRY_FORWARD");
        assertThat(carried.get(0).source()).isEqualTo("SKEPTIC");
        assertThat(carried.get(0).verdict())
                .hasValueSatisfying(v -> assertThat(v.text()).isEqualTo("Comment"));
    }

    @Test
    void anEntryDatedTheDayBeforeTheJobInUtcIsStillItsOwn() {
        // the skill dates entries in the user's zone, so a run just after midnight UTC can write yesterday's date
        Job review =
                job(1, JobType.REVIEW).head(sha('2')).at("2026-12-03T00:30:00Z").build();
        List<ReviewRunJson> rows = ReviewHistory.rows(List.of(review), LOG);
        assertThat(rows)
                .filteredOn(r -> r.source().equals("SKEPTIC"))
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.kind()).isEqualTo("RE_REVIEW");
                    assertThat(r.verdict()).isPresent();
                });
        assertThat(rows).hasSize(3);
    }

    @Test
    void aNegativeCostIsLeftOut() {
        Job odd = job(1, JobType.REVIEW).cost("-1.00", 3).build();
        assertThat(ReviewHistory.rows(List.of(odd), List.of()).getFirst().costUsd())
                .isEmpty();
        Job free = job(2, JobType.CARRY_FORWARD).cost("0", 0).build();
        assertThat(ReviewHistory.rows(List.of(free), List.of()).getFirst().costUsd())
                .contains(BigDecimal.ZERO);
    }

    @Test
    void aJobThatNeverStartedIsDatedByItsCreation() {
        Job queued = job(1, JobType.REVIEW)
                .status(JobStatus.QUEUED)
                .queuedAt("2026-12-06T07:00:00Z")
                .build();
        assertThat(ReviewHistory.rows(List.of(queued), List.of()).getFirst().date())
                .isEqualTo("2026-12-06T07:00:00Z");
    }

    @Test
    void contextIsTheReviewsOwnStringParamCutToTheLimit() {
        assertThat(ReviewHistory.context("{\"context\":\"look here\"}")).contains("look here");
        assertThat(ReviewHistory.context("{\"context\":42}")).isEmpty();
        assertThat(ReviewHistory.context("{\"context\":\"  \"}")).isEmpty();
        assertThat(ReviewHistory.context("{}")).isEmpty();
        assertThat(ReviewHistory.context("not json")).isEmpty();
        assertThat(ReviewHistory.context("{\"context\":\"" + "c".repeat(3000) + "\"}"))
                .hasValueSatisfying(c -> assertThat(c).hasSize(ReviewHistory.MAX_TEXT));
        Job export =
                job(1, JobType.EXPORT).params("{\"context\":\"not a review\"}").build();
        assertThat(ReviewHistory.rows(List.of(export), List.of()).getFirst().context())
                .isEmpty();
    }

    @Test
    void headsAreLeftOutUnlessTheContractTakesThem() {
        assertThat(ReviewHistory.head("ABCDEF1")).contains("abcdef1");
        assertThat(ReviewHistory.head("abcdef"))
                .as("six digits are too short for the contract")
                .isEmpty();
        assertThat(ReviewHistory.head("xyz1234")).isEmpty();
        assertThat(ReviewHistory.names(sha('a').hex(), "aaaaaa")).isTrue();
        assertThat(ReviewHistory.names(sha('a').hex(), "AAAAAAA")).isTrue();
        assertThat(ReviewHistory.names(sha('a').hex(), "aaaaa")).isFalse();
        assertThat(ReviewHistory.names(sha('a').hex(), "aaaaab")).isFalse();
        Job noHead = new ReviewStatusFixtures.JobBuilder(ReviewStatusFixtures.id(9), JobType.EXPORT)
                .head("not-a-sha")
                .build();
        assertThat(ReviewHistory.rows(List.of(noHead), List.of()).getFirst().head())
                .isEqualTo(Optional.empty());
    }
}
