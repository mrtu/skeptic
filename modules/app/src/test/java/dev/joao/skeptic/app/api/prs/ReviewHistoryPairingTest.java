package dev.joao.skeptic.app.api.prs;

import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.job;
import static dev.joao.skeptic.app.api.prs.ReviewStatusFixtures.sha;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.prs.ReviewHistory.Heading;
import dev.joao.skeptic.app.api.prs.ReviewHistory.Recorded;
import dev.joao.skeptic.app.api.prs.ReviewHistory.ReviewRunJson;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.reviewfile.LogEntry;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Wave UXa review, UX3-1 and UX3-4: which log entry a job wrote. A job that recorded its entries is paired with exactly
 * those, and the guesses for the others no longer misattribute an export's entry, a review's export before it, or a
 * review that promoted and then ended NEEDS_ATTENTION.
 */
class ReviewHistoryPairingTest {

    static final LocalDate DAY = LocalDate.parse("2026-12-08");
    static final LocalDate SKILL = LocalDate.parse("2026-09-09");

    static LogEntry entry(String kind, String sha, String verdict) {
        return new LogEntry(DAY, kind, sha, SKILL, verdict, List.of());
    }

    static List<String> summary(List<ReviewRunJson> rows) {
        return rows.stream()
                .map(r -> r.kind() + " " + r.source() + " "
                        + r.job().map(j -> j.substring(22)).orElse("-") + " "
                        + r.verdict().map(v -> v.text()).orElse("-"))
                .toList();
    }

    static String at(int hour) {
        return "2026-12-08T%02d:00:00Z".formatted(hour);
    }

    @Test
    void aReviewQueuedWithoutAHeadPairsThroughTheHeadItRecorded() {
        Job headless = job(1, JobType.REVIEW).head("").at(at(9)).build();
        List<LogEntry> log = List.of(entry("initial review", sha('1').hex().substring(0, 10), "Approve"));

        assertThat(summary(ReviewHistory.rows(List.of(headless), log)))
                .as("without what was recorded: two rows for one run")
                .hasSize(2);
        List<ReviewRunJson> rows = ReviewHistory.rows(
                List.of(headless), log, j -> new Recorded(Optional.of(sha('1').hex()), false, false, List.of()));
        assertThat(summary(rows)).containsExactly("INITIAL SKEPTIC 0001 Approve");
        assertThat(rows.getFirst().head())
                .as("the row shows the head it reviewed")
                .contains(sha('1').hex());
    }

    @Test
    void aReviewThatExportedFirstIsOneRowWithItsHumanPass() {
        Job review = job(1, JobType.REVIEW).head(sha('2')).at(at(9)).build();
        List<LogEntry> log = List.of(
                entry("re-review", "2222222", "Approve"),
                entry("human pass", "1111111", "Request Changes"),
                new LogEntry(DAY.minusDays(3), "initial review", "1111111", SKILL, "Request Changes", List.of()));

        List<ReviewRunJson> rows =
                ReviewHistory.rows(List.of(review), log, j -> new Recorded(Optional.empty(), false, true, List.of()));

        assertThat(summary(rows))
                .as("its export's human pass is not a run outside Skeptic")
                .containsExactly("RE_REVIEW SKEPTIC 0001 Approve", "INITIAL FILE_LOG - Request Changes");
        assertThat(summary(ReviewHistory.rows(List.of(review), log)))
                .as("a review that exported nothing leaves a human pass before it alone")
                .containsExactly(
                        "RE_REVIEW SKEPTIC 0001 Approve",
                        "HUMAN_PASS FILE_LOG - Request Changes",
                        "INITIAL FILE_LOG - Request Changes");
    }

    @Test
    void anExportOnAMovedPrLeavesTheCarryForwardsEntryAlone() {
        // The export ran while the PR had moved to head 2: its job names 2, its entry the reviewed head 1. The carry
        // forward to 2 ran later that day and wrote an entry naming 2.
        Job export = job(1, JobType.EXPORT).head(sha('2')).at(at(9)).build();
        Job carry = job(2, JobType.CARRY_FORWARD).head(sha('2')).at(at(10)).build();
        List<LogEntry> log =
                List.of(entry("human pass", "2222222", "Carried"), entry("human pass", "1111111", "Exported"));

        List<ReviewRunJson> rows = ReviewHistory.rows(List.of(export, carry), log);

        assertThat(summary(rows))
                .containsExactly("CARRY_FORWARD SKEPTIC 0002 Carried", "HUMAN_PASS SKEPTIC 0001 Exported");
    }

    @Test
    void recordedEntriesPairExactlyAroundAManualRunOnTheSameHeadAndDay() {
        Job first = job(1, JobType.REVIEW).head(sha('5')).at(at(9)).build();
        Job second = job(2, JobType.REVIEW).head(sha('5')).at(at(15)).build();
        // Newest first: the second job's entry, a manual run's, the first job's
        List<LogEntry> log = List.of(
                entry("re-review", "5555555", "Second"),
                entry("re-review", "5555555", "Manual"),
                entry("re-review", "5555555", "First"));

        assertThat(summary(ReviewHistory.rows(List.of(first, second), log)))
                .as("guessed, the second job takes the manual entry")
                .contains("RE_REVIEW SKEPTIC 0002 Manual");

        Map<Job, Recorded> recorded = Map.of(
                first,
                new Recorded(
                        Optional.empty(),
                        false,
                        false,
                        List.of(new Heading(DAY, "re-review", "5555555", Optional.of(1)))),
                second,
                new Recorded(
                        Optional.empty(),
                        false,
                        false,
                        List.of(new Heading(DAY, "re-review", "5555555", Optional.of(3)))));
        assertThat(summary(ReviewHistory.rows(List.of(first, second), log, recorded::get)))
                .containsExactly(
                        "RE_REVIEW SKEPTIC 0002 Second", "RE_REVIEW SKEPTIC 0001 First", "RE_REVIEW FILE_LOG - Manual");
    }

    @Test
    void aCarryThatExportedFirstShowsItsCarriedEntryNotItsExports() {
        // FIX-27: the carry records both entries it wrote, the export's human pass first, then its own carried one.
        // Both are human passes, so the row is the newest one written, and the export's is not a run outside Skeptic
        Job carry = job(1, JobType.CARRY_FORWARD).head(sha('2')).at(at(10)).build();
        List<LogEntry> log = List.of(
                entry("human pass", "2222222", "Carried"),
                entry("human pass", "1111111", "Exported"),
                new LogEntry(DAY.minusDays(3), "initial review", "1111111", SKILL, "Approve", List.of()));
        Recorded recorded = new Recorded(
                Optional.empty(),
                false,
                false,
                List.of(
                        new Heading(DAY, "human pass", "1111111", Optional.of(2)),
                        new Heading(DAY, "human pass", "2222222", Optional.of(3))));

        assertThat(summary(ReviewHistory.rows(List.of(carry), log, j -> recorded)))
                .containsExactly("CARRY_FORWARD SKEPTIC 0001 Carried", "INITIAL FILE_LOG - Approve");
    }

    @Test
    void aJobPairsWithTheEntryWhoseHeadingItRecordedEvenWhereAGuessWouldNot() {
        // Recorded the day after in UTC terms, at a head the job row does not name: the heading decides
        Job review =
                job(1, JobType.REVIEW).head(sha('7')).at("2026-12-11T09:00:00Z").build();
        List<LogEntry> log = List.of(entry("re-review", "abcdef1", "Mine"), entry("re-review", "7777777", "Not mine"));

        List<ReviewRunJson> rows = ReviewHistory.rows(
                List.of(review),
                log,
                j -> new Recorded(Optional.empty(), false, false, List.of(new Heading(DAY, "Re-Review", "ABCDEF1"))));

        assertThat(summary(rows)).containsExactly("RE_REVIEW SKEPTIC 0001 Mine", "RE_REVIEW FILE_LOG - Not mine");
    }

    /** UX-3 smaller: the API takes a context of 2,000 characters in code points, so the history shows all of it. */
    @Test
    void aContextIsCutInCodePointsAsTheApiCountsIt() {
        String emoji = "\uD83D\uDE00".repeat(2_000);
        assertThat(ReviewHistory.cut(emoji)).isEqualTo(emoji);
        assertThat(ReviewHistory.cut(emoji + "x")).isEqualTo(emoji);
        assertThat(ReviewHistory.cut("x" + emoji)).isEqualTo("x" + "\uD83D\uDE00".repeat(1_999));
    }

    @Test
    void aReviewThatPromotedAndThenNeededAttentionIsOneRow() {
        Job review = job(1, JobType.REVIEW)
                .head(sha('3'))
                .status(JobStatus.NEEDS_ATTENTION)
                .at(at(9))
                .build();
        List<LogEntry> log = List.of(entry("initial review", "3333333", "Comment"));

        assertThat(ReviewHistory.rows(List.of(review), log))
                .as("not known to have promoted")
                .hasSize(2);
        assertThat(summary(ReviewHistory.rows(
                        List.of(review), log, j -> new Recorded(Optional.empty(), true, false, List.of()))))
                .containsExactly("INITIAL SKEPTIC 0001 Comment");
    }
}
