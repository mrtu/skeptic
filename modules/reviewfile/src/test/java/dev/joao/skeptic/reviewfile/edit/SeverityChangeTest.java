package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.SectionBlock;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A severity change keeps the finding's id and section and is recorded as a log row ({@code SKILL.md} "Finding
 * IDs are permanent", R014, R041).
 */
class SeverityChangeTest {

    private static final String W2_BLOCK = """
            ##### 201-W2 - Refill uses wall-clock time
            - **Where:** `src/main/java/io/example/export/ExportLimiter.java:61`
            - **Raised:** 2026-02-02 · **Status:** Open
            - **What:** The refill reads `System.currentTimeMillis()`.
            - **Failure:** An NTP step backwards stops the refill until the clock catches up, so exports fail for that long.
            - **Rule:** Concurrency & Performance - monotonic clocks for intervals
            """;

    @Test
    void promotionKeepsTheIdAndSectionAndIsRecordedInTheRow() {
        ReviewFile file = load(PR_201);
        LogRow change = LogRow.severityChange(
                id("201-W2"), Disposition.OPEN, Severity.BLOCKER, "an NTP step stops every export");

        ReviewFile edited = ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.HUMAN_PASS, rows(file, change)))
                .orElseThrow();

        String text = text(edited);
        assertThat(text)
                .contains(
                        W2_BLOCK + "- **Severity:** Blocker (changed from Warning on 2026-02-10)\n\n#### Suggestions");
        assertThat(text)
                .contains(
                        "| 201-W2 | Open | Severity changed from Warning to Blocker: an NTP step stops every export |");
        // Still under Warnings, after 201-W1, with its W id
        List<Block> blocks = edited.blocks();
        int w2 = indexOf(blocks, "201-W2");
        assertThat(blocks.get(w2 - 1))
                .isInstanceOfSatisfying(
                        FindingBlock.class, f -> assertThat(f.id()).isEqualTo(id("201-W1")));
        assertThat(((FindingBlock) blocks.get(w2)).fields())
                .containsEntry("Severity", "Blocker (changed from Warning on 2026-02-10)");
        assertThat(blocks)
                .noneMatch(b -> b instanceof SectionBlock s && s.heading().contains("Blockers"));
        assertThat(ReviewFileEditor.findingIds(edited)).isEqualTo(ReviewFileEditor.findingIds(file));
        // Only the finding block and the new entry differ
        assertThat(removed(file, edited)).singleElement().isInstanceOf(FindingBlock.class);
        assertThat(added(file, edited)).hasSize(2);
        assertStable(edited);
    }

    @Test
    void aSecondChangeReplacesTheSeverityLine() {
        ReviewFile file = load(PR_201);
        ReviewFile promoted = ReviewFileEditor.appendLogEntry(
                        file,
                        entry(
                                LogEntryKind.HUMAN_PASS,
                                rows(
                                        file,
                                        LogRow.severityChange(
                                                id("201-W2"), Disposition.OPEN, Severity.BLOCKER, "worse"))))
                .orElseThrow();

        ReviewFile demoted = ReviewFileEditor.appendLogEntry(
                        promoted,
                        entry(
                                LogEntryKind.RE_REVIEW,
                                rows(
                                        promoted,
                                        LogRow.severityChange(
                                                id("201-W2"), Disposition.REGRESSED, Severity.SUGGESTION, "milder"))))
                .orElseThrow();

        String text = text(demoted);
        // The Regressed row sets the Status line as well
        assertThat(text)
                .contains(W2_BLOCK.replace("**Status:** Open", "**Status:** Regressed")
                        + "- **Severity:** Suggestion (changed from Blocker on 2026-02-10)\n\n");
        assertThat(text).doesNotContain("- **Severity:** Blocker");
        assertThat(text).contains("| 201-W2 | Regressed | Severity changed from Blocker to Suggestion: milder |");
    }

    @Test
    void theViewOfTheWrittenFileReportsTheCurrentSeverity() {
        ReviewFile file = load(PR_201);
        LogRow change = LogRow.severityChange(id("201-W2"), Disposition.OPEN, Severity.BLOCKER, "worse");

        ReviewFile edited = ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.HUMAN_PASS, rows(file, change)))
                .orElseThrow();

        Finding w2 = view(parse(text(edited)), "201-W2");
        assertThat(w2.severity()).isEqualTo(Severity.BLOCKER);
        assertThat(w2.id().letter()).isEqualTo(Severity.WARNING);
        assertThat(view(parse(text(edited)), "201-W1").severity()).isEqualTo(Severity.WARNING);
    }

    @Test
    void aChangeTheSkillRecordedOnlyInTheLogIsReadFromTheNewestRow() {
        // The skill records a change in the log and leaves the block alone (SKILL.md "Finding IDs are permanent")
        String older = "| 201-W2 | Open | Raised: `ExportLimiter.java:61` refills from the wall clock |";
        String source = source(PR_201)
                .replace(
                        "## Review log\n\n",
                        "## Review log\n\n### 2026-02-05 - re-review @ `3333333333` (skill 2026-09-09) - Request Changes\n\n"
                                + "Second pass.\n\n| ID | Disposition | Rationale |\n|---|---|---|\n"
                                + "| 201-W1 | Open | still there |\n"
                                + "| 201-W2 | Open | Severity changed from Warning to Suggestion: only on a clock step |\n"
                                + "| 201-S1 | Open | still there |\n| 201-N1 | Open | still there |\n\n")
                .replace(
                        older,
                        "| 201-W2 | Open | Severity changed from Warning to Blocker: first pass thought worse |");

        assertThat(view(parse(source), "201-W2").severity()).isEqualTo(Severity.SUGGESTION);
        assertThat(view(parse(source), "201-S1").severity()).isEqualTo(Severity.SUGGESTION);
    }

    @Test
    void theSeverityLineWinsOverAnOlderLogRow() {
        String source = source(PR_201)
                .replace(
                        "- **Rule:** Concurrency & Performance - monotonic clocks for intervals\n",
                        "- **Rule:** Concurrency & Performance - monotonic clocks for intervals\n"
                                + "- **Severity:** Nitpick (changed from Blocker on 2026-02-09)\n")
                .replace(
                        "| 201-W2 | Open | Raised: `ExportLimiter.java:61` refills from the wall clock |",
                        "| 201-W2 | Open | Severity changed from Warning to Blocker: worse |");

        assertThat(view(parse(source), "201-W2").severity()).isEqualTo(Severity.NIT);
    }

    /** PR 201 after an export set 201-W2 to Blocker on 2026-02-10, then a pass on {@code date} logged {@code row}. */
    private static String exportedThenLogged(String date, String row) {
        ReviewFile exported = ReviewFileEditor.appendLogEntry(
                        load(PR_201),
                        entry(
                                LogEntryKind.HUMAN_PASS,
                                rows(
                                        load(PR_201),
                                        LogRow.severityChange(
                                                id("201-W2"), Disposition.OPEN, Severity.BLOCKER, "worse"))))
                .orElseThrow();
        return text(exported)
                .replace(
                        "## Review log\n\n",
                        "## Review log\n\n### " + date + " - re-review @ `3333333333` (skill 2026-09-09) - Request"
                                + " Changes\n\nThird pass.\n\n| ID | Disposition | Rationale |\n|---|---|---|\n"
                                + "| 201-W1 | Open | still there |\n" + row + "\n"
                                + "| 201-S1 | Open | still there |\n| 201-N1 | Open | still there |\n\n");
    }

    @Test
    void aNewerLogRowBeatsTheSeverityLineALaterPassLeftAlone() {
        // Wave M2b review, N12-3: the view said BLOCKER after the re-review logged the finding back to Warning
        String source = exportedThenLogged(
                "2026-02-12", "| 201-W2 | Open | Severity changed from Blocker to Warning: milder |");

        assertThat(source).contains("- **Severity:** Blocker (changed from Warning on 2026-02-10)");
        assertThat(view(parse(source), "201-W2").severity()).isEqualTo(Severity.WARNING);
    }

    @Test
    void aRowAboveTheEntryThatWroteTheLineBeatsItOnTheSameDay() {
        // Wave M2c review, F13-7: a review's export set Blocker and the review that followed in the same job logged
        // Blocker to Warning the same day. Entries are newest first, so the row above the human pass is newer
        String source = exportedThenLogged(
                "2026-02-10", "| 201-W2 | Open | Severity changed from Blocker to Warning: same day |");

        assertThat(source).contains("- **Severity:** Blocker (changed from Warning on 2026-02-10)");
        assertThat(view(parse(source), "201-W2").severity()).isEqualTo(Severity.WARNING);
    }

    @Test
    void aRowOfTheSameDayBelowTheEntryThatWroteTheLineDoesNotBeatIt() {
        String exported = exportedThenLogged(
                "2026-02-12", "| 201-W2 | Open | Severity changed from Blocker to Warning: milder |");
        // The same rows again, now as an older entry of 2026-02-10 below the human pass that wrote the line
        String older = "### 2026-02-10 - re-review @ `3333333333` (skill 2026-09-09) - Request Changes\n\nOlder.\n\n"
                + "| ID | Disposition | Rationale |\n|---|---|---|\n| 201-W1 | Open | still there |\n"
                + "| 201-W2 | Open | Severity changed from Warning to Suggestion: older |\n"
                + "| 201-S1 | Open | still there |\n| 201-N1 | Open | still there |\n\n";
        int pass = exported.indexOf("- human pass @");
        int next = exported.indexOf("\n### ", pass) + 1;
        String source = exported.substring(0, next) + older + exported.substring(next);
        String withoutNewer = source.replace(
                "| 201-W2 | Open | Severity changed from Blocker to Warning: milder |",
                "| 201-W2 | Open | still there |");

        assertThat(view(parse(withoutNewer), "201-W2").severity()).isEqualTo(Severity.BLOCKER);
    }

    @Test
    void aRowWhoseFromIsASeverityTheFindingNeverHadIsNotAChange() {
        // N12-3: any rationale that started "Severity changed from Nitpick to Blocker" set a Warning's severity
        String source = source(PR_201)
                .replace(
                        "| 201-W2 | Open | Raised: `ExportLimiter.java:61` refills from the wall clock |",
                        "| 201-W2 | Open | Severity changed from Nitpick to Blocker: quoting another review |");

        assertThat(view(parse(source), "201-W2").severity()).isEqualTo(Severity.WARNING);
    }

    @Test
    void theNextChangeIsLoggedFromTheSeverityTheViewReads() {
        String source = exportedThenLogged(
                "2026-02-12", "| 201-W2 | Open | Severity changed from Blocker to Warning: milder |");
        ReviewFile file = parse(source);
        // An entry dated after the newest one, as an export dates its pass
        NewLogEntry next = new NewLogEntry(
                java.time.LocalDate.of(2026, 2, 13),
                LogEntryKind.HUMAN_PASS,
                entry(LogEntryKind.HUMAN_PASS, List.of()).head(),
                entry(LogEntryKind.HUMAN_PASS, List.of()).skillVersion(),
                Verdict.REQUEST_CHANGES,
                "Edits the reviewer made in Skeptic.",
                rows(file, LogRow.severityChange(id("201-W2"), Disposition.OPEN, Severity.SUGGESTION, "milder still")));

        String text = text(ReviewFileEditor.appendLogEntry(file, next).orElseThrow());

        assertThat(text).contains("| 201-W2 | Open | Severity changed from Warning to Suggestion: milder still |");
        assertThat(text).contains("- **Severity:** Suggestion (changed from Warning on 2026-02-13)");
        assertThat(view(parse(text), "201-W2").severity()).isEqualTo(Severity.SUGGESTION);
    }

    @Test
    void anUnreadableSeverityLineFallsBackToTheIdLetter() {
        ReviewFile file = parse(
                source(PR_201)
                        .replace(
                                "- **Rule:** Concurrency & Performance - monotonic clocks for intervals\n",
                                "- **Rule:** Concurrency & Performance - monotonic clocks for intervals\n- **Severity:** urgent\n"));

        assertThat(view(file, "201-W2").severity()).isEqualTo(Severity.WARNING);
    }

    private static Finding view(ReviewFile file, String id) {
        return file.buildView().findings().stream()
                .filter(f -> f.id().toString().equals(id))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void changingToTheCurrentSeverityIsRefused() {
        ReviewFile file = load(PR_201);
        LogRow change = LogRow.severityChange(id("201-W2"), Disposition.OPEN, Severity.WARNING, "same");

        EditResult<ReviewFile> result =
                ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.HUMAN_PASS, rows(file, change)));

        assertThat(result.reasons()).containsExactly("201-W2 is already a Warning");
    }

    @Test
    void aClosedFindingCannotChangeSeverity() {
        ReviewFile file =
                ReviewFileEditor.removeFinding(load(PR_201), id("201-W2")).orElseThrow();
        LogRow change = LogRow.severityChange(id("201-W2"), Disposition.FIXED, Severity.BLOCKER, "fixed anyway");

        EditResult<ReviewFile> result =
                ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.HUMAN_PASS, rows(file, change)));

        assertThat(result.reasons())
                .containsExactly(
                        "201-W2 changes severity, so it must stay in the Findings section as Open or Regressed");
    }

    private static int indexOf(List<Block> blocks, String id) {
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i) instanceof FindingBlock f && f.id().toString().equals(id)) {
                return i;
            }
        }
        throw new AssertionError("no " + id);
    }
}
