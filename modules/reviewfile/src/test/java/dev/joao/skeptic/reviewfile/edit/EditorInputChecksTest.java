package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.SectionBlock;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Edits a hostile or unusual file or value would turn into a wrong file, or a throw (Fable M2a R3-2 to R3-8). */
class EditorInputChecksTest {

    private static NewFinding finding(String title, String where, String what) {
        return new NewFinding(
                Severity.WARNING,
                title,
                where,
                LocalDate.of(2026, 2, 10),
                what,
                Optional.of("A failing export retries five times."),
                "Concurrency & Performance - one gate for every path");
    }

    private static NewFinding finding() {
        return finding("Retry ignores the limiter", "`src/Retry.java:33`", "Retries call the exporter directly.");
    }

    private static String withPrRow(String value) {
        return source(PR_201)
                .replace("| PR | [#201](https://github.com/example/repo/pull/201) |", "| PR | " + value + " |");
    }

    // R3-2

    @Test
    void thePrNumberIsTheFirstNumberInThePrRow() {
        ReviewFile file = parse(withPrRow("#201 (stack 2 of 3)"));

        assertThat(ReviewFileEditor.nextFreeId(file, Severity.WARNING)).contains(id("201-W3"));
        assertThat(ReviewFileEditor.insertFinding(file, finding()).orElseThrow().id())
                .isEqualTo(id("201-W3"));
        assertThat(file.buildView().metadata().orElseThrow().pr().value()).isEqualTo(201);
    }

    @Test
    void aPrRowThatDisagreesWithTheFindingIdsIsRefused() {
        ReviewFile file = parse(withPrRow("#202"));

        EditResult<InsertedFinding> result = ReviewFileEditor.insertFinding(file, finding());

        assertThat(result.reasons())
                .containsExactly("the PR row says #202, but the file's findings use 201; fix the PR row first");
    }

    @Test
    void aPrRowWithoutALeadingNumberHasNoPrNumber() {
        ReviewFile file = parse(withPrRow("see the stack, #201"));

        assertThat(ReviewFileEditor.nextFreeId(file, Severity.WARNING)).isEmpty();
    }

    // R3-3

    @Test
    void anIdWithAHugeNumberIsRefusedNotThrown() {
        ReviewFile file = parse(source(PR_201)
                .replace(
                        "Free text the parser does not model",
                        "Compare 201-W99999999999, free text the parser does not model"));

        EditResult<InsertedFinding> result = ReviewFileEditor.insertFinding(file, finding());

        assertThat(result.reasons())
                .containsExactly("201-W99999999999 has a number too large to follow, so no new W id can be chosen");
        assertThat(ReviewFileEditor.nextFreeId(file, Severity.WARNING)).isEmpty();
        // Another letter is unaffected
        assertThat(ReviewFileEditor.nextFreeId(file, Severity.BLOCKER)).contains(id("201-B1"));
    }

    // R3-4

    @ParameterizedTest
    @ValueSource(strings = {" ", " ", "\u0085", "\u000b", "\f", "\u0000", "\u001b"})
    void lineSeparatorsAndControlCharactersAreRefusedInEveryField(String bad) {
        NewFinding inTitle = finding("Retry" + bad + "ignores", "`a/B.java:3`", "w");
        NewFinding inWhat = finding("Retry", "`a/B.java:3`", "w" + bad + "x");

        assertThat(ReviewFileEditor.insertFinding(load(PR_201), inTitle).reasons())
                .containsExactly("title must be one line without control characters");
        assertThat(ReviewFileEditor.insertFinding(load(PR_201), inWhat).reasons())
                .containsExactly("What must be one line without control characters");
        assertThat(ReviewFileEditor.setMetadataRow(load(PR_201), "Repo", "a" + bad + "b")
                        .reasons())
                .containsExactly("the value of Repo must be one line without control characters");
    }

    @Test
    void aTabIsAllowed() {
        assertThat(ReviewFileEditor.insertFinding(load(PR_201), finding("Retry", "`a/B.java:3`", "a\tb"))
                        .isApplied())
                .isTrue();
    }

    // R3-5

    @Test
    void aValueCannotCarryASecondField() {
        NewFinding bad = finding("Retry", "`a/B.java:3` · **Status:** Fixed", "w **Rule** x");

        assertThat(ReviewFileEditor.insertFinding(load(PR_201), bad).reasons())
                .containsExactly(
                        "Where must not contain the field marker **Status:**",
                        "What must not contain the field marker **Rule**");
    }

    @Test
    void boldTextThatIsNotAFieldIsAllowed() {
        InsertedFinding inserted = ReviewFileEditor.insertFinding(
                        load(PR_201), finding("Retry **never** waits", "`a/B.java:3`", "It is **not** limited: ever"))
                .orElseThrow();

        Finding view = inserted.file().buildView().findings().stream()
                .filter(f -> f.id().equals(inserted.id()))
                .findFirst()
                .orElseThrow();
        assertThat(view.status()).contains("Open");
        assertThat(view.where()).contains("a/B.java:3");
    }

    // R3-6

    @Test
    void removingTheLastFindingOfASectionKeepsTextAfterIt() {
        String note = "---\n\nReviewer note: the limiter is also used by the import path.\n\n";
        ReviewFile file = parse(source(PR_201).replace("## Design notes", note + "## Design notes"));

        ReviewFile edited = ReviewFileEditor.removeFinding(file, id("201-N1")).orElseThrow();

        String before = text(file);
        assertThat(text(edited))
                .isEqualTo(before.substring(0, before.indexOf("#### Nitpicks"))
                        + note
                        + before.substring(before.indexOf("## Design notes")));
        assertThat(ReviewFileEditor.findingIds(edited)).doesNotContain(id("201-N1"));
        assertStable(edited);
    }

    @Test
    void removingAFindingKeepsTextAfterItsFencedBlock() {
        String fenced =
                "- **Rule:** Spelling & Locale\n\n```java\nlog.warn(\"exeeded\");\n```\n\nA loose paragraph.\n\n";
        ReviewFile file = parse(source(PR_201).replace("- **Rule:** Spelling & Locale\n\n", fenced));

        ReviewFile edited = ReviewFileEditor.removeFinding(file, id("201-N1")).orElseThrow();

        assertThat(text(edited)).doesNotContain("exeeded").contains("A loose paragraph.\n\n## Design notes");
        assertStable(edited);
    }

    @Test
    void removingAFindingInTheMiddleKeepsTextAfterIt() {
        String withNote =
                "- **Rule:** Concurrency & Performance - per-tenant limits\n\nSee also the design notes.\n\n##### 201-W2";
        ReviewFile file = parse(source(PR_201)
                .replace("- **Rule:** Concurrency & Performance - per-tenant limits\n\n##### 201-W2", withNote));

        ReviewFile edited = ReviewFileEditor.removeFinding(file, id("201-W1")).orElseThrow();

        assertThat(text(edited)).contains("#### Warnings (should fix)\n\nSee also the design notes.\n\n##### 201-W2");
        assertStable(edited);
    }

    // R3-7

    @Test
    void aReviewLogHeadingWithASuffixIsUsed() {
        ReviewFile file = parse(source(PR_201).replace("## Review log\n", "## Review log (newest first)\n"));

        ReviewFile edited = ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.RE_REVIEW, rows(file)))
                .orElseThrow();

        String text = text(edited);
        assertThat(text).doesNotContain("## Review log\n");
        assertThat(text).contains("## Review log (newest first)\n\n### 2026-02-10 - re-review");
        assertThat(edited.blocks().stream()
                        .filter(b -> b instanceof SectionBlock s && s.heading().startsWith("## Review log")))
                .hasSize(1);
    }

    // R3-8

    @Test
    void aRegressedRowSetsTheStatusLine() {
        ReviewFile file = load(PR_201);

        ReviewFile edited = ReviewFileEditor.appendLogEntry(
                        file,
                        entry(
                                LogEntryKind.RE_REVIEW,
                                rows(file, LogRow.of(id("201-W1"), Disposition.REGRESSED, "came back at line 44"))))
                .orElseThrow();

        assertThat(statusOf(edited, "201-W1")).contains("Regressed");
        assertThat(statusOf(edited, "201-W2")).contains("Open");
        assertThat(text(edited)).contains("- **Raised:** 2026-02-02 · **Status:** Regressed\n- **What:** One static");
        assertStable(edited);
    }

    @Test
    void anOpenRowSetsARegressedStatusBackToOpen() {
        ReviewFile regressed = ReviewFileEditor.setStatus(load(PR_201), id("201-W1"), Disposition.REGRESSED)
                .orElseThrow();

        ReviewFile edited = ReviewFileEditor.appendLogEntry(regressed, entry(LogEntryKind.RE_REVIEW, rows(regressed)))
                .orElseThrow();

        assertThat(statusOf(edited, "201-W1")).contains("Open");
    }

    @Test
    void anAgreeingRowLeavesTheBlockAlone() {
        ReviewFile file = load(PR_201);

        ReviewFile edited = ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.RE_REVIEW, rows(file)))
                .orElseThrow();

        assertThat(removed(file, edited)).isEmpty();
    }

    @Test
    void aFindingWithoutAStatusLineCannotTakeARegressedRow() {
        ReviewFile file = parse(source(PR_201)
                .replace(
                        "- **Where:** `src/main/java/io/example/export/ExportLimiter.java:40-52`\n- **Raised:** 2026-02-02 · **Status:** Open\n",
                        "- **Where:** `src/main/java/io/example/export/ExportLimiter.java:40-52`\n"));

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(
                file,
                entry(LogEntryKind.RE_REVIEW, rows(file, LogRow.of(id("201-W1"), Disposition.REGRESSED, "back"))));

        assertThat(result.reasons()).containsExactly("finding 201-W1 has no Status field to update");
    }

    private static Optional<String> statusOf(ReviewFile file, String id) {
        return file.buildView().findings().stream()
                .filter(f -> f.id().toString().equals(id))
                .findFirst()
                .orElseThrow()
                .status();
    }
}
