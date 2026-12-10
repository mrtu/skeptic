package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.LogEntryBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.SectionBlock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Appending a Review log entry. The rules are those {@code review_lint.py} applies to the newest entry, and
 * {@code human pass} gets the same ones as {@code re-review} (DESIGN §7.9 edit 2), so the refusals run for
 * both kinds.
 */
class AppendLogEntryTest {

    @Test
    void reReviewGoesFirstUnderTheReviewLogHeadingWithARowPerId() {
        ReviewFile file = load(PR_201);
        List<LogRow> rows = List.of(
                LogRow.of(id("201-W1"), Disposition.OPEN, "`ExportLimiter.java:40-52` still has one bucket"),
                LogRow.of(id("201-W2"), Disposition.OPEN, "`ExportLimiter.java:61` still reads the wall clock"),
                LogRow.of(id("201-S1"), Disposition.OPEN, "`ExportLimiter.java:18` unchanged"),
                LogRow.of(id("201-N1"), Disposition.OPEN, "`ExportLimiter.java:70` unchanged"));

        ReviewFile edited = ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.RE_REVIEW, rows))
                .orElseThrow();

        String expectedEntry = """
                ### 2026-02-10 - re-review @ `abcdef0123` (skill 2026-09-09) - Request Changes

                Second pass on the new head.

                | ID | Disposition | Rationale |
                |---|---|---|
                | 201-W1 | Open | `ExportLimiter.java:40-52` still has one bucket |
                | 201-W2 | Open | `ExportLimiter.java:61` still reads the wall clock |
                | 201-S1 | Open | `ExportLimiter.java:18` unchanged |
                | 201-N1 | Open | `ExportLimiter.java:70` unchanged |

                """;
        String before = text(file);
        String anchor = "## Review log\n\n";
        int at = before.indexOf(anchor) + anchor.length();
        assertThat(text(edited)).isEqualTo(before.substring(0, at) + expectedEntry + before.substring(at));

        List<LogEntry> log = edited.buildView().logEntries();
        assertThat(log).hasSize(2);
        assertThat(log.getFirst().kind()).isEqualTo("re-review");
        assertThat(log.getFirst().date()).isEqualTo(PASS_DATE);
        assertThat(log.getFirst().dispositions()).hasSize(4);
        assertThat(log.get(1).kind()).isEqualTo("initial review");
        assertStable(edited);
    }

    @Test
    void humanPassIsWrittenWithItsKindAndVerdict() {
        ReviewFile file = load(PR_201);
        NewLogEntry entry = new NewLogEntry(
                PASS_DATE,
                LogEntryKind.HUMAN_PASS,
                NEW_HEAD,
                SKILL,
                Verdict.NEEDS_DISCUSSION,
                "Edits made in Skeptic.",
                rows(file));

        ReviewFile edited = ReviewFileEditor.appendLogEntry(file, entry).orElseThrow();

        LogEntryBlock first = edited.blocks().stream()
                .filter(LogEntryBlock.class::isInstance)
                .map(LogEntryBlock.class::cast)
                .findFirst()
                .orElseThrow();
        assertThat(first.rawText())
                .startsWith("### 2026-02-10 - human pass @ `abcdef0123` (skill 2026-09-09) - Needs Discussion\n\n"
                        + "Edits made in Skeptic.\n");
        assertThat(first.kind()).isEqualTo("human pass");
        assertThat(first.verdict()).isEqualTo("Needs Discussion");
        assertThat(first.sha()).isEqualTo("abcdef0123");
        assertThat(first.skill()).isEqualTo(SKILL);
    }

    @Test
    void initialReviewAddsTheReviewLogSectionAfterTheFindings() {
        ReviewFile file = load(PR_202);
        NewLogEntry entry = new NewLogEntry(
                LocalDate.of(2026, 2, 4),
                LogEntryKind.INITIAL_REVIEW,
                NEW_HEAD,
                SKILL,
                Verdict.REQUEST_CHANGES,
                "First pass. Raised 202-W1.",
                List.of(LogRow.of(id("202-W1"), Disposition.OPEN, "Raised: `SettingsCache.java:22` never expires")));

        ReviewFile edited = ReviewFileEditor.appendLogEntry(file, entry).orElseThrow();

        String before = text(file);
        int at = before.indexOf("## Not verified");
        String inserted = """
                ## Review log

                ### 2026-02-04 - initial review @ `abcdef0123` (skill 2026-09-09) - Request Changes

                First pass. Raised 202-W1.

                | ID | Disposition | Rationale |
                |---|---|---|
                | 202-W1 | Open | Raised: `SettingsCache.java:22` never expires |

                """;
        assertThat(text(edited)).isEqualTo(before.substring(0, at) + inserted + before.substring(at));
        assertThat(added(file, edited)).hasSize(2).first().isInstanceOf(SectionBlock.class);
        assertThat(removed(file, edited)).isEmpty();
        assertStable(edited);
    }

    @Test
    void withoutAFindingsSectionTheReviewLogGoesBeforeNotVerified() {
        String source = source(PR_202);
        int findings = source.indexOf("## Findings");
        int notVerified = source.indexOf("## Not verified");
        ReviewFile file = parse(source.substring(0, findings) + source.substring(notVerified));
        NewLogEntry entry = new NewLogEntry(
                LocalDate.of(2026, 2, 4),
                LogEntryKind.INITIAL_REVIEW,
                NEW_HEAD,
                SKILL,
                Verdict.APPROVE,
                "First pass. The finding the verdict names was dropped before the file was saved.",
                List.of(LogRow.of(id("202-W1"), Disposition.NOT_RELEVANT, "The cache was removed from the PR")));

        ReviewFile edited = ReviewFileEditor.appendLogEntry(file, entry).orElseThrow();

        assertThat(text(edited))
                .contains("no Review log yet, as a first pass looks before its log entry is written.\n\n"
                        + "## Review log\n\n### 2026-02-04 - initial review");
        assertThat(text(edited))
                .contains("| 202-W1 | Not relevant | The cache was removed from the PR |\n\n## Not verified\n");
        assertStable(edited);
    }

    @Test
    void anEntryWithNoRowsIsRefusedWhileTheFileHasAnId() {
        ReviewFile file = load(PR_201);

        EditResult<ReviewFile> result =
                ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.HUMAN_PASS, List.of()));

        assertThat(result.reasons()).containsExactly("R022: no row for 201-N1, 201-S1, 201-W1, 201-W2");
    }

    @Test
    void aFileWithNoIdTakesAnEntryWithNoTable() {
        // UX1-1: R022 asks for a row per id, and a review that raised nothing has none to give
        String source = """
                # PR #202 Review - x

                ## Findings

                No findings.

                ## Review log

                ### 2026-02-04 - initial review @ `1111111111` (skill 2026-09-09) - Approve

                Nothing to raise.

                ## Not verified

                All.
                """;
        ReviewFile file = parse(source);
        NewLogEntry entry = new NewLogEntry(
                PASS_DATE,
                LogEntryKind.HUMAN_PASS,
                NEW_HEAD,
                SKILL,
                Verdict.APPROVE,
                "Carried forward, nothing to carry.",
                List.of());

        ReviewFile edited = ReviewFileEditor.appendLogEntry(file, entry).orElseThrow();

        assertThat(text(edited))
                .isEqualTo(source.replace(
                        "## Review log\n\n",
                        "## Review log\n\n### 2026-02-10 - human pass @ `abcdef0123` (skill 2026-09-09) - Approve\n\n"
                                + "Carried forward, nothing to carry.\n\n"));
        assertThat(edited.buildView().logEntries().getFirst().kind()).isEqualTo("human pass");
        assertThat(edited.buildView().logEntries().getFirst().dispositions()).isEmpty();
        assertStable(edited);
    }

    @Test
    void anOpenRowLeavesAStatusWithAQualifierOutOfParenthesesAsItWas() {
        // UX1-2: the lint reads the first word of "Open - partially addressed" and so must the editor
        for (String status : List.of(
                "Open - partially addressed, see the thread",
                "Open; reduced to the import path",
                "Open – the bound was moved",
                "Open — kept",
                "Open [narrowed]",
                "Open (reduced)",
                "Open.")) {
            String source = source(PR_201).replaceFirst("\\*\\*Status:\\*\\* Open", "**Status:** " + status);
            ReviewFile file = parse(source);

            ReviewFile edited = ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.HUMAN_PASS, rows(file)))
                    .orElseThrow();

            assertThat(text(edited)).as(status).contains("**Status:** " + status + "\n");
            assertThat(removed(file, edited)).as(status).isEmpty();
        }
    }

    @Test
    void aRegressedRowStillRewritesAnOpenStatusWithAQualifier() {
        String source = source(PR_201).replaceFirst("\\*\\*Status:\\*\\* Open", "**Status:** Open - partly");
        ReviewFile file = parse(source);

        ReviewFile edited = ReviewFileEditor.appendLogEntry(
                        file,
                        entry(
                                LogEntryKind.HUMAN_PASS,
                                rows(file, LogRow.of(id("201-W1"), Disposition.REGRESSED, "Back again"))))
                .orElseThrow();

        assertThat(text(edited)).contains("**Status:** Regressed\n").doesNotContain("Open - partly");
    }

    @Test
    void anEntryOnTheSameDateAsTheNewestIsAccepted() {
        ReviewFile file = load(PR_201);
        NewLogEntry entry = new NewLogEntry(
                LocalDate.of(2026, 2, 2),
                LogEntryKind.RE_REVIEW,
                NEW_HEAD,
                SKILL,
                Verdict.APPROVE,
                "Same day.",
                rows(file));

        assertThat(ReviewFileEditor.appendLogEntry(file, entry).isApplied()).isTrue();
    }

    @Test
    void anInitialReviewIsRefusedWhenTheLogHasAnEntry() {
        ReviewFile file = load(PR_201);

        EditResult<ReviewFile> result =
                ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.INITIAL_REVIEW, rows(file)));

        assertThat(result.reasons()).singleElement().asString().contains("initial review must be the first");
    }

    @ParameterizedTest
    @EnumSource(
            value = LogEntryKind.class,
            names = {"RE_REVIEW", "HUMAN_PASS"})
    void aMissingRowIsRefused(LogEntryKind kind) {
        ReviewFile file = load(PR_201);
        List<LogRow> rows = new ArrayList<>(rows(file));
        rows.removeIf(r -> r.id().equals(id("201-S1")));

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry(kind, rows));

        assertThat(result.reasons()).containsExactly("R022: no row for 201-S1");
    }

    @ParameterizedTest
    @EnumSource(
            value = LogEntryKind.class,
            names = {"RE_REVIEW", "HUMAN_PASS"})
    void aRemovedFindingStillNeedsARowBecauseItsIdIsInTheLog(LogEntryKind kind) {
        ReviewFile file =
                ReviewFileEditor.removeFinding(load(PR_201), id("201-N1")).orElseThrow();
        List<LogRow> rows = new ArrayList<>(rows(file));
        rows.removeIf(r -> r.id().equals(id("201-N1")));

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry(kind, rows));

        assertThat(result.reasons()).containsExactly("R022: no row for 201-N1");
    }

    @ParameterizedTest
    @EnumSource(
            value = LogEntryKind.class,
            names = {"RE_REVIEW", "HUMAN_PASS"})
    void anIdMentionedInTheOpeningNeedsARow(LogEntryKind kind) {
        ReviewFile file = load(PR_201);
        NewLogEntry entry = new NewLogEntry(
                PASS_DATE,
                kind,
                NEW_HEAD,
                SKILL,
                Verdict.APPROVE,
                "Compared with 201-B7 from the old branch.",
                rows(file));

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry);

        assertThat(result.reasons()).containsExactly("R022: no row for 201-B7");
    }

    @ParameterizedTest
    @EnumSource(
            value = LogEntryKind.class,
            names = {"RE_REVIEW", "HUMAN_PASS"})
    void aDuplicateRowIsRefused(LogEntryKind kind) {
        ReviewFile file = load(PR_201);
        List<LogRow> rows = new ArrayList<>(rows(file));
        rows.add(LogRow.of(id("201-W1"), Disposition.OPEN, "Again"));

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry(kind, rows));

        assertThat(result.reasons()).containsExactly("R022: 201-W1 has more than one row");
    }

    @ParameterizedTest
    @EnumSource(
            value = LogEntryKind.class,
            names = {"RE_REVIEW", "HUMAN_PASS"})
    void aBlankRationaleIsRefused(LogEntryKind kind) {
        ReviewFile file = load(PR_201);
        List<LogRow> rows = rows(file, LogRow.of(id("201-W2"), Disposition.OPEN, "  "));

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry(kind, rows));

        assertThat(result.reasons()).containsExactly("R025: 201-W2 has an empty rationale");
    }

    @ParameterizedTest
    @EnumSource(
            value = LogEntryKind.class,
            names = {"RE_REVIEW", "HUMAN_PASS"})
    void aRationaleThatWouldBreakTheTableIsRefused(LogEntryKind kind) {
        ReviewFile file = load(PR_201);

        for (String rationale : List.of("a | b", "two\nlines")) {
            List<LogRow> rows = rows(file, LogRow.of(id("201-W2"), Disposition.OPEN, rationale));
            EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry(kind, rows));
            assertThat(result.reasons())
                    .containsExactly("201-W2 has a rationale with '|' or a line break, which would break the table");
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = LogEntryKind.class,
            names = {"RE_REVIEW", "HUMAN_PASS"})
    void aClosedDispositionForAListedFindingIsRefused(LogEntryKind kind) {
        ReviewFile file = load(PR_201);
        List<LogRow> rows = rows(file, LogRow.of(id("201-W1"), Disposition.VOIDED, "Was never a defect"));

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry(kind, rows));

        assertThat(result.reasons())
                .containsExactly("R024: 201-W1 is Voided but is still in the Findings section; remove its block first");
    }

    @ParameterizedTest
    @EnumSource(
            value = LogEntryKind.class,
            names = {"RE_REVIEW", "HUMAN_PASS"})
    void anOpenDispositionForARemovedFindingIsRefused(LogEntryKind kind) {
        ReviewFile file =
                ReviewFileEditor.removeFinding(load(PR_201), id("201-W1")).orElseThrow();
        List<LogRow> rows = rows(file, LogRow.of(id("201-W1"), Disposition.REGRESSED, "Back again"));

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry(kind, rows));

        assertThat(result.reasons())
                .containsExactly("R024: 201-W1 is Regressed but has no block in the Findings section");
    }

    @ParameterizedTest
    @EnumSource(
            value = LogEntryKind.class,
            names = {"RE_REVIEW", "HUMAN_PASS"})
    void aRowForAnIdTheFileHasNeverSeenIsRefused(LogEntryKind kind) {
        ReviewFile file = load(PR_201);
        List<LogRow> rows = new ArrayList<>(rows(file));
        // 201-W1 re-lettered as a Blocker: the lint's R041
        rows.add(LogRow.of(id("201-B1"), Disposition.FIXED, "Gone"));

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry(kind, rows));

        assertThat(result.reasons())
                .containsExactly("R041: 201-B1 is not in the file; insert a new finding before logging it");
    }

    @ParameterizedTest
    @EnumSource(
            value = LogEntryKind.class,
            names = {"RE_REVIEW", "HUMAN_PASS"})
    void anEntryOlderThanTheNewestIsRefused(LogEntryKind kind) {
        ReviewFile file = load(PR_201);
        NewLogEntry entry = new NewLogEntry(
                LocalDate.of(2026, 2, 1), kind, NEW_HEAD, SKILL, Verdict.APPROVE, "Backdated.", rows(file));

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry);

        assertThat(result.reasons())
                .containsExactly("R021: the entry is dated 2026-02-01, before the newest entry of 2026-02-02;"
                        + " entries are newest first");
    }

    @Test
    void theOpeningMustBeProse() {
        ReviewFile file = load(PR_201);
        for (String opening : List.of(" ", "Fine.\n| not | a row |", "### Not a heading")) {
            NewLogEntry entry = new NewLogEntry(
                    PASS_DATE, LogEntryKind.RE_REVIEW, NEW_HEAD, SKILL, Verdict.APPROVE, opening, rows(file));
            assertThat(ReviewFileEditor.appendLogEntry(file, entry).isApplied())
                    .as("opening %s", opening)
                    .isFalse();
        }
    }

    @Test
    void aMultiLineOpeningIsKept() {
        ReviewFile file = load(PR_201);
        NewLogEntry entry = new NewLogEntry(
                PASS_DATE,
                LogEntryKind.RE_REVIEW,
                NEW_HEAD,
                SKILL,
                Verdict.APPROVE,
                "Rebased onto master.\nOne substantive commit.",
                rows(file));

        ReviewFile edited = ReviewFileEditor.appendLogEntry(file, entry).orElseThrow();

        assertThat(text(edited))
                .contains("### 2026-02-10 - re-review @ `abcdef0123` (skill 2026-09-09) - Approve\n\n"
                        + "Rebased onto master.\nOne substantive commit.\n\n| ID |");
        assertStable(edited);
    }

    @Test
    void severalProblemsAreReportedTogether() {
        ReviewFile file = load(PR_201);
        List<LogRow> rows = List.of(
                LogRow.of(id("201-W1"), Disposition.FIXED, ""), LogRow.of(id("201-W2"), Disposition.OPEN, "Still"));

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.HUMAN_PASS, rows));

        assertThat(result.reasons())
                .containsExactlyInAnyOrder(
                        "R025: 201-W1 has an empty rationale",
                        "R022: no row for 201-N1, 201-S1",
                        "R024: 201-W1 is Fixed but is still in the Findings section; remove its block first");
        assertThat(result).isInstanceOf(EditResult.Rejected.class);
    }
}
