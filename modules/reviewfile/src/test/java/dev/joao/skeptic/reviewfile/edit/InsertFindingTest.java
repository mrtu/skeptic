package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.SectionBlock;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A human-added finding gets the next free id for its letter and goes under its severity section (DESIGN §7.8). */
class InsertFindingTest {

    private static NewFinding finding(Severity severity) {
        return new NewFinding(
                severity,
                "Retry ignores the limiter",
                "`src/main/java/io/example/export/ExportRetry.java:33`",
                LocalDate.of(2026, 2, 10),
                "Retries call the exporter directly.",
                Optional.of("A failing export retries five times and none of them are limited."),
                "Concurrency & Performance - one gate for every path");
    }

    private static String block(String id, boolean blank) {
        return "##### " + id + " - Retry ignores the limiter\n"
                + "- **Where:** `src/main/java/io/example/export/ExportRetry.java:33`\n"
                + "- **Raised:** 2026-02-10 · **Status:** Open\n"
                + "- **What:** Retries call the exporter directly.\n"
                + "- **Failure:** A failing export retries five times and none of them are limited.\n"
                + "- **Rule:** Concurrency & Performance - one gate for every path\n"
                + (blank ? "\n" : "");
    }

    @Test
    void goesAtTheEndOfItsSectionWithTheNextFreeId() {
        ReviewFile file = load(PR_201);

        InsertedFinding inserted =
                ReviewFileEditor.insertFinding(file, finding(Severity.WARNING)).orElseThrow();

        assertThat(inserted.id()).isEqualTo(id("201-W3"));
        String before = text(file);
        int at = before.indexOf("#### Suggestions");
        assertThat(text(inserted.file()))
                .isEqualTo(before.substring(0, at) + block("201-W3", true) + before.substring(at));
        assertThat(added(file, inserted.file())).singleElement().isInstanceOf(FindingBlock.class);
        assertThat(removed(file, inserted.file())).isEmpty();
        Finding view = inserted.file().buildView().findings().get(2);
        assertThat(view.id()).isEqualTo(id("201-W3"));
        assertThat(view.status()).contains("Open");
        assertThat(view.raised()).contains(LocalDate.of(2026, 2, 10));
        assertStable(inserted.file());
    }

    @Test
    void aClosedIdIsNeverReused() {
        ReviewFile file =
                ReviewFileEditor.removeFinding(load(PR_201), id("201-W2")).orElseThrow();

        InsertedFinding inserted =
                ReviewFileEditor.insertFinding(file, finding(Severity.WARNING)).orElseThrow();

        assertThat(inserted.id()).isEqualTo(id("201-W3"));
    }

    @Test
    void theNextIdIsAboveEveryNumberUsedWithTheLetter() {
        // review_lint.py R042 compares a new id with the highest number of its letter in the previous
        // version, across every id-shaped token, so a mention of another PR's finding counts too
        ReviewFile file = parse(source(PR_201).replace("Free text the parser", "Like 17280-W9, free text the parser"));

        assertThat(ReviewFileEditor.nextFreeId(file, Severity.WARNING)).contains(id("201-W10"));
        assertThat(ReviewFileEditor.nextFreeId(file, Severity.BLOCKER)).contains(id("201-B1"));
        assertThat(ReviewFileEditor.nextFreeId(file, Severity.NIT)).contains(id("201-N2"));
    }

    @Test
    void aMissingSectionIsCreatedBeforeLowerSeverities() {
        ReviewFile file = load(PR_201);

        InsertedFinding inserted =
                ReviewFileEditor.insertFinding(file, finding(Severity.BLOCKER)).orElseThrow();

        assertThat(inserted.id()).isEqualTo(id("201-B1"));
        String before = text(file);
        int at = before.indexOf("#### Warnings");
        assertThat(text(inserted.file()))
                .isEqualTo(before.substring(0, at) + "#### Blockers (must fix)\n\n" + block("201-B1", true)
                        + before.substring(at));
        assertThat(added(file, inserted.file())).hasSize(2).first().isInstanceOf(SectionBlock.class);
        assertStable(inserted.file());
    }

    @Test
    void aMissingLowestSectionGoesAtTheEndOfTheFindings() {
        ReviewFile file = load(PR_202);

        InsertedFinding inserted = ReviewFileEditor.insertFinding(file, finding(Severity.SUGGESTION))
                .orElseThrow();

        String before = text(file);
        int at = before.indexOf("## Not verified");
        assertThat(text(inserted.file()))
                .isEqualTo(before.substring(0, at) + "#### Suggestions\n\n" + block("202-S1", true)
                        + before.substring(at));
        assertStable(inserted.file());
    }

    @Test
    void aSectionBetweenTwoOthersGoesInSeverityOrder() {
        ReviewFile file =
                ReviewFileEditor.removeFinding(load(PR_201), id("201-S1")).orElseThrow();
        assertThat(text(file)).doesNotContain("#### Suggestions");

        InsertedFinding inserted = ReviewFileEditor.insertFinding(file, finding(Severity.SUGGESTION))
                .orElseThrow();

        assertThat(inserted.id()).isEqualTo(id("201-S2"));
        assertThat(text(inserted.file()))
                .contains("per-tenant limits\n\n##### 201-W2")
                .contains("monotonic clocks for intervals\n\n#### Suggestions\n\n##### 201-S2")
                .contains("one gate for every path\n\n#### Nitpicks\n");
    }

    @Test
    void compactLayoutGetsNoBlankLines() {
        ReviewFile file = load(PR_203);

        InsertedFinding inserted =
                ReviewFileEditor.insertFinding(file, finding(Severity.BLOCKER)).orElseThrow();

        assertThat(text(inserted.file()))
                .contains("## Findings\n#### Blockers (must fix)\n" + block("203-B1", false)
                        + "#### Warnings (should fix)\n");
        assertStable(inserted.file());

        InsertedFinding second = ReviewFileEditor.insertFinding(inserted.file(), finding(Severity.WARNING))
                .orElseThrow();

        assertThat(text(second.file()))
                .contains("validate at the boundary\n" + block("203-W2", false) + "## Not verified\n");
        assertStable(second.file());
    }

    @Test
    void aNitpickNeedsNoFailureLine() {
        NewFinding nit = new NewFinding(
                Severity.NIT,
                "Name reads oddly",
                "`src/main/java/io/example/export/ExportLimiter.java:12`",
                LocalDate.of(2026, 2, 10),
                "`lim` could be `limiter`.",
                Optional.empty(),
                "Code Hygiene - names");

        InsertedFinding inserted =
                ReviewFileEditor.insertFinding(load(PR_201), nit).orElseThrow();

        assertThat(inserted.id()).isEqualTo(id("201-N2"));
        assertThat(text(inserted.file()))
                .contains("##### 201-N2 - Name reads oddly\n"
                        + "- **Where:** `src/main/java/io/example/export/ExportLimiter.java:12`\n"
                        + "- **Raised:** 2026-02-10 · **Status:** Open\n"
                        + "- **What:** `lim` could be `limiter`.\n"
                        + "- **Rule:** Code Hygiene - names\n\n## Design notes");
    }

    @Test
    void aFindingOutsideNitpicksNeedsAFailureLine() {
        NewFinding warning = new NewFinding(
                Severity.WARNING, "t", "`a/B.java:1`", LocalDate.of(2026, 2, 10), "w", Optional.empty(), "r");

        EditResult<InsertedFinding> result = ReviewFileEditor.insertFinding(load(PR_201), warning);

        assertThat(result.reasons()).containsExactly("R012: a Warning needs a Failure line");
    }

    @Test
    void fieldsMustBeOneNonBlankLine() {
        NewFinding bad = new NewFinding(
                Severity.SUGGESTION,
                "two\n##### 201-B1 - injected",
                " ",
                LocalDate.of(2026, 2, 10),
                "w",
                Optional.of("f\rg"),
                "r");

        EditResult<InsertedFinding> result = ReviewFileEditor.insertFinding(load(PR_201), bad);

        assertThat(result.reasons())
                .containsExactlyInAnyOrder(
                        "title must be one line without control characters",
                        "Where is blank",
                        "Failure must be one line without control characters");
    }

    @Test
    void aFileWithoutFindingsOrPrIsRefused() {
        ReviewFile noFindings = parse(source(PR_201).replace("## Findings\n", "## Observations\n"));
        ReviewFile noPr =
                parse(source(PR_201).replace("| PR | [#201](https://github.com/example/repo/pull/201) |\n", ""));

        assertThat(ReviewFileEditor.insertFinding(noFindings, finding(Severity.WARNING))
                        .reasons())
                .containsExactly("the file has no Findings section");
        assertThat(ReviewFileEditor.insertFinding(noPr, finding(Severity.WARNING))
                        .reasons())
                .containsExactly("the metadata table has no PR row, so the new id has no PR number");
        assertThat(ReviewFileEditor.nextFreeId(noPr, Severity.WARNING)).isEmpty();
    }
}
