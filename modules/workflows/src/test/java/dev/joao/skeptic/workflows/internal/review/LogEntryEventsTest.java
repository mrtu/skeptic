package dev.joao.skeptic.workflows.internal.review;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RecordingJobEvents;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The {@code review-log-entry} events a job emits for the Review log entries it wrote (FIX-27), which the app's history
 * pairs the job with exactly (wave UXa review, UX3-4).
 */
class LogEntryEventsTest {

    private static final JobId JOB = JobId.of("01JF0000000000000000000001");

    private final RecordingJobEvents events = new RecordingJobEvents(new MutableClock());

    private static String file(String... headings) {
        StringBuilder log = new StringBuilder();
        for (String heading : headings) {
            log.append("### ").append(heading).append("\n\nA pass.\n\n");
        }
        return """
                # PR #101 Review - Something

                | Review metadata | |
                |---|---|
                | PR | [#101](https://github.com/example/repo/pull/101) |
                | Reviewed at head | `96c6d8484715281fdbe6dd51828350e4a113ae41` |
                | Skill version | 2026-09-09 |
                | Verdict | Approve |

                ## Summary
                Fine.

                ## Findings
                No findings.

                ## Not verified
                Nothing.

                ## Review log
                """ + log + "## Verdict\n**Approve.**\n";
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** The headings the summaries carry, read back as the app's history reads them (anchored on the last " @ "). */
    private List<Map<String, Object>> details() {
        Pattern summary =
                Pattern.compile("(\\d{4}-\\d{2}-\\d{2}) (.{1,64}) @ ([0-9a-fA-F]{1,40}), entry (\\d{1,9}) of the log");
        return events.events().stream()
                .filter(e -> e.type().equals(LogEntryEvents.TYPE))
                .map(e -> {
                    assertThat(e.detail())
                            .as("JobEvent.detail is a trace step in the contract")
                            .isEmpty();
                    Matcher m = summary.matcher(e.summary());
                    assertThat(m.matches()).as(e.summary()).isTrue();
                    return Map.<String, Object>of(
                            "date",
                            m.group(1),
                            "kind",
                            m.group(2),
                            "sha",
                            m.group(3),
                            "position",
                            Long.parseLong(m.group(4)));
                })
                .toList();
    }

    @Test
    void theEntriesTheFileGainedAreRecordedOldestFirstWithTheirPlace() {
        String before = file("2026-12-01 - initial review @ `1111111` (skill 2026-09-09) - Approve");
        String after = file(
                "2026-12-03 - re-review @ `3333333` (skill 2026-09-09) - Approve",
                "2026-12-02 - human pass @ `1111111` (skill 2026-09-09) - Approve",
                "2026-12-01 - initial review @ `1111111` (skill 2026-09-09) - Approve");

        LogEntryEvents.emitWritten(events, JOB, Optional.of(bytes(before)), bytes(after));

        assertThat(details())
                .containsExactly(
                        Map.of("date", "2026-12-02", "kind", "human pass", "sha", "1111111", "position", 2L),
                        Map.of("date", "2026-12-03", "kind", "re-review", "sha", "3333333", "position", 3L));
        assertThat(events.events())
                .extracting(JobEvent::summary)
                .containsExactly(
                        "2026-12-02 human pass @ 1111111, entry 2 of the log",
                        "2026-12-03 re-review @ 3333333, entry 3 of the log");
    }

    @Test
    void aFirstReviewRecordsItsOneEntryAsTheFirst() {
        String after = file("2026-12-01 - initial review @ `1111111` (skill 2026-09-09) - Approve");

        LogEntryEvents.emitWritten(events, JOB, Optional.empty(), bytes(after));

        assertThat(details())
                .singleElement()
                .satisfies(d ->
                        assertThat(d).containsEntry("kind", "initial review").containsEntry("position", 1L));
    }

    @Test
    void aWriterThatDroppedOlderEntriesStillRecordsTheNewest() {
        String before = file(
                "2026-12-02 - human pass @ `1111111` (skill 2026-09-09) - Approve",
                "2026-12-01 - initial review @ `1111111` (skill 2026-09-09) - Approve");
        String after = file("2026-12-03 - re-review @ `3333333` (skill 2026-09-09) - Approve");

        LogEntryEvents.emitWritten(events, JOB, Optional.of(bytes(before)), bytes(after));

        assertThat(details())
                .singleElement()
                .satisfies(d -> assertThat(d).containsEntry("kind", "re-review").containsEntry("position", 1L));
    }

    @Test
    void theNewestAloneWhenTheFileBeforeIsGone() {
        String after = file(
                "2026-12-02 - human pass @ `1111111` (skill 2026-09-09) - Approve",
                "2026-12-01 - initial review @ `1111111` (skill 2026-09-09) - Approve");

        LogEntryEvents.emitNewest(events, JOB, bytes(after));

        assertThat(details())
                .singleElement()
                .satisfies(
                        d -> assertThat(d).containsEntry("kind", "human pass").containsEntry("position", 2L));
    }

    @Test
    void aHostileKindIsCleanedAndCutAndAnUnreadableFileRecordsNothing() {
        String hostile = "re-review‮\u0007\u001b[31m" + "x".repeat(200);
        String after = file("2026-12-03 - " + hostile + " @ `3333333` (skill 2026-09-09) - Approve");

        LogEntryEvents.emitWritten(events, JOB, Optional.empty(), bytes(after));
        LogEntryEvents.emitWritten(events, JOB, Optional.empty(), bytes("not a review file \u0000"));
        LogEntryEvents.emitNewest(events, JOB, new byte[] {(byte) 0xFF, (byte) 0xFE});

        assertThat(details()).allSatisfy(d -> {
            String kind = (String) d.get("kind");
            assertThat(kind.codePointCount(0, kind.length())).isLessThanOrEqualTo(LogEntryEvents.KIND_LIMIT);
            assertThat(kind).doesNotContain("‮", "\u0007", "\u001b");
        });
        assertThat(events.events()).as("the hostile entry only").hasSize(1);
    }

    @Test
    void atMostFiveEntriesAreRecordedForOneWrite() {
        String[] headings = new String[8];
        for (int i = 0; i < headings.length; i++) {
            headings[i] = "2026-12-0" + (9 - i) + " - human pass @ `1111111` (skill 2026-09-09) - Approve";
        }

        LogEntryEvents.emitWritten(events, JOB, Optional.empty(), bytes(file(headings)));

        assertThat(details())
                .hasSize(LogEntryEvents.MAX_ENTRIES)
                .extracting(d -> d.get("position"))
                .containsExactly(4L, 5L, 6L, 7L, 8L);
    }
}
