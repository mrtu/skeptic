package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An edit of a finding the file has closed lapses, and the export goes on with the rest (wave M2b review, W-2). The
 * edit is {@code REPLACED}, closed by the export's job, with the reason in {@code closed_reason}.
 */
class StaleEditTest {
    @TempDir
    Path dir;

    private ExportFixture f;
    private final DocumentedRulesLint rules = new DocumentedRulesLint();

    @AfterEach
    void close() {
        if (f != null) {
            f.close();
        }
    }

    private String column(PendingEdit edit, String column) {
        return f.jdbc()
                .sql("SELECT " + column + " FROM pending_edit WHERE id = ?")
                .param(edit.id().value())
                .query(String.class)
                .single();
    }

    /** A re-review fixed 301-W2 and removed it from Findings while the user's edits waited. */
    private void reReviewFixesW2(boolean merged) throws IOException {
        String text = MergeStatusTest.w2Fixed(f.fixtureText());
        Files.writeString(f.reviewFile, text);
        if (merged) {
            var view = ReviewFileParser.create()
                    .parse(text.getBytes(StandardCharsets.UTF_8))
                    .file()
                    .orElseThrow()
                    .buildView();
            FindingsModule.merger(f.db.dataSource(), f.ids).mergeAndPersist(PR, view, f.job());
        }
    }

    @Test
    void aVoidOfAFindingAReReviewFixedLapsesAndTheOtherEditsAreExported() throws IOException {
        f = new ExportFixture(dir);
        PendingEdit voided = recorded(f.edits.voidFinding(f.key("301-W2"), "Not a problem", "joao"));
        PendingEdit severity = recorded(f.edits.changeSeverity(f.key("301-W1"), Severity.BLOCKER, "joao"));
        reReviewFixesW2(true);
        var job = f.job();

        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, job));

        assertThat(result).isInstanceOf(ExportResult.Exported.class);
        ExportResult.Exported exported = (ExportResult.Exported) result;
        assertThat(exported.edits()).containsExactly(severity.id());
        assertThat(exported.lapsed()).singleElement().satisfies(l -> {
            assertThat(l.edit()).isEqualTo(voided.id());
            assertThat(l.reason()).contains("301-W2").contains("Fixed");
        });
        assertThat(column(voided, "state")).isEqualTo("REPLACED");
        assertThat(column(voided, "closed_by")).isEqualTo(job.value());
        assertThat(column(voided, "closed_reason")).contains("301-W2 is no longer in the Findings section");
        assertThat(column(severity, "state")).isEqualTo("EXPORTED");
        assertThat(f.fileText()).contains("| 301-W1 | Open | Severity changed from Warning to Blocker");
        assertThat(f.fileText()).contains("| 301-W2 | Fixed | No change in this pass |");
        assertThat(f.column(f.key("301-W2"), "status")).contains("FIXED");
        assertThat(f.edits.pending(PR)).isEmpty();
    }

    @Test
    void anEditOfAFindingTheFileNoLongerHasLapsesBeforeTheStoreKnows() throws IOException {
        f = new ExportFixture(dir);
        PendingEdit text = recorded(f.edits.changeSeverity(f.key("301-W2"), Severity.NIT, "joao"));
        PendingEdit other = recorded(f.edits.voidFinding(f.key("301-S1"), "Strings are fine", "joao"));
        reReviewFixesW2(false);

        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.Exported.class);
        assertThat(((ExportResult.Exported) result).edits()).containsExactly(other.id());
        assertThat(column(text, "state")).isEqualTo("REPLACED");
        assertThat(f.fileText()).doesNotContain("##### 301-S1");
    }

    @Test
    void whenEveryEditLapsedNothingIsWrittenAndTheyAreClosed() throws IOException {
        f = new ExportFixture(dir);
        PendingEdit voided = recorded(f.edits.voidFinding(f.key("301-W2"), "Not a problem", "joao"));
        reReviewFixesW2(true);
        String before = f.fileText();

        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.NothingPending.class);
        assertThat(((ExportResult.NothingPending) result).lapsed())
                .extracting(ExportResult.Lapsed::edit)
                .containsExactly(voided.id());
        assertThat(column(voided, "state")).isEqualTo("REPLACED");
        assertThat(f.fileText()).isEqualTo(before);
        // The file as it is was linted before anything lapsed (F13-1), and nothing was exported
        assertThat(rules.seen).containsExactly(before);
    }

    @Test
    void aLapseIsKeptWhenTheRestOfTheExportFailsTheLint() throws IOException {
        f = new ExportFixture(dir);
        PendingEdit voided = recorded(f.edits.voidFinding(f.key("301-W2"), "Not a problem", "joao"));
        PendingEdit severity = recorded(f.edits.changeSeverity(f.key("301-W1"), Severity.BLOCKER, "joao"));
        reReviewFixesW2(true);
        ExportLint failsTheExport = (file, pr, skill, previous) -> previous.isPresent()
                ? dev.joao.skeptic.reviewfile.lint.LintResult.failed(
                        java.util.List.of(dev.joao.skeptic.reviewfile.lint.LintViolation.of("R022", 1, "no row")), "no")
                : dev.joao.skeptic.reviewfile.lint.LintResult.passed("ok");

        ExportResult result = f.exporter(failsTheExport).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.LintFailed.class);
        assertThat(column(voided, "state")).isEqualTo("REPLACED");
        assertThat(column(severity, "state")).isEqualTo("PENDING");
        FindingKey w1 = f.key("301-W1");
        assertThat(f.edits.pending(w1)).containsExactly(severity);
    }

    /** The edits of 301-W1, 301-W2 and 301-S1, made before the file was cut. */
    private java.util.List<PendingEdit> threeEdits() {
        return java.util.List.of(
                recorded(f.edits.changeSeverity(f.key("301-W1"), Severity.BLOCKER, "joao")),
                recorded(f.edits.voidFinding(f.key("301-W2"), "Not a problem", "joao")),
                recorded(f.edits.changeSeverity(f.key("301-S1"), Severity.WARNING, "joao")));
    }

    private void assertAllPending(java.util.List<PendingEdit> made) {
        assertThat(f.edits.pending(PR)).containsExactlyElementsOf(made);
        for (PendingEdit e : made) {
            assertThat(column(e, "state")).isEqualTo("PENDING");
        }
    }

    @Test
    void anEmptyFileLapsesNothing() throws IOException {
        f = new ExportFixture(dir);
        var made = threeEdits();
        Files.writeString(f.reviewFile, "");

        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result)
                .isNotInstanceOf(ExportResult.NothingPending.class)
                .isNotInstanceOf(ExportResult.Exported.class);
        assertAllPending(made);
        assertThat(f.fileText()).isEmpty();
    }

    @Test
    void aFileCutAfterTheFindingsHeadingLapsesNothing() throws IOException {
        f = new ExportFixture(dir);
        var made = threeEdits();
        String text = f.fixtureText();
        Files.writeString(f.reviewFile, text.substring(0, text.indexOf("## Findings") + "## Findings\n".length()));

        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result)
                .isNotInstanceOf(ExportResult.NothingPending.class)
                .isNotInstanceOf(ExportResult.Exported.class);
        assertAllPending(made);
    }

    @Test
    void aFileCutBeforeW2IsReadOnlyAndLapsesNothing() throws IOException {
        f = new ExportFixture(dir);
        var made = threeEdits();
        String text = f.fixtureText();
        Files.writeString(f.reviewFile, text.substring(0, text.indexOf("##### 301-W2")));

        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.ReadOnly.class);
        assertAllPending(made);
    }

    @Test
    void aFindingMissingFromALintingFileLapsesOnlyWhenItsNewestLogRowClosesIt() throws IOException {
        f = new ExportFixture(dir);
        var made = threeEdits();
        // 301-W2 left the Findings section, but the newest row still has it Open: nothing closed it
        Files.writeString(f.reviewFile, f.fixtureText().replaceAll("(?s)##### 301-W2.*?(?=#### Suggestions)", ""));
        ExportLint lenient = (file, pr, skill, previous) -> dev.joao.skeptic.reviewfile.lint.LintResult.passed("ok");

        ExportResult result = f.exporter(lenient).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.Refused.class);
        assertAllPending(made);
    }

    @Test
    void anEditOfAnIdALintingFileNamesNowhereLapsesAndTheRestIsExported() throws IOException {
        // Wave M3 review, F16-3: the file was replaced by a fresh initial review that has no 301-W2 at all, and the
        // store still has it OPEN. No row keeps it open, so its edit lapses instead of refusing every export
        f = new ExportFixture(dir);
        var made = threeEdits();
        Files.writeString(
                f.reviewFile,
                f.fixtureText()
                        .replaceAll("(?s)##### 301-W2.*?(?=#### Suggestions)", "")
                        .replaceAll("\\| 301-W2 \\|[^\\n]*\\n", "")
                        .replace("301-W2, ", ""));
        assertThat(f.fileText()).doesNotContain("301-W2");
        ExportLint lenient = (file, pr, skill, previous) -> dev.joao.skeptic.reviewfile.lint.LintResult.passed("ok");

        ExportResult result = f.exporter(lenient).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.Exported.class);
        ExportResult.Exported exported = (ExportResult.Exported) result;
        assertThat(exported.edits())
                .containsExactly(made.get(0).id(), made.get(2).id());
        assertThat(exported.lapsed()).singleElement().satisfies(l -> {
            assertThat(l.edit()).isEqualTo(made.get(1).id());
            assertThat(l.reason()).contains("301-W2", "names it nowhere");
        });
        assertThat(column(made.get(1), "state")).isEqualTo("REPLACED");
        assertThat(f.edits.pending(PR)).isEmpty();
    }

    @Test
    void aFileThatFailsTheLintAsItIsLapsesNothingEvenWhenTheLogClosesTheFinding() throws IOException {
        f = new ExportFixture(dir);
        PendingEdit voided = recorded(f.edits.voidFinding(f.key("301-W2"), "Not a problem", "joao"));
        reReviewFixesW2(false);
        ExportLint failsAsItIs = (file, pr, skill, previous) -> previous.isEmpty()
                ? dev.joao.skeptic.reviewfile.lint.LintResult.failed(
                        java.util.List.of(dev.joao.skeptic.reviewfile.lint.LintViolation.of("R030", 1, "cut")), "no")
                : dev.joao.skeptic.reviewfile.lint.LintResult.passed("ok");

        ExportResult result = f.exporter(failsAsItIs).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.ReadOnly.class);
        assertThat(column(voided, "state")).isEqualTo("PENDING");
    }

    @Test
    void aPrsClosedEditsAreListedWithTheirReasonAndWhenNewestFirst() throws IOException {
        f = new ExportFixture(dir);
        PendingEdit undone = recorded(f.edits.changeSeverity(f.key("301-S1"), Severity.WARNING, "joao"));
        f.clock.advance(java.time.Duration.ofMinutes(1));
        f.edits.undo(undone.id(), "maria");
        PendingEdit voided = recorded(f.edits.voidFinding(f.key("301-W2"), "Not a problem", "joao"));
        PendingEdit severity = recorded(f.edits.changeSeverity(f.key("301-W1"), Severity.BLOCKER, "joao"));
        reReviewFixesW2(true);
        f.clock.advance(java.time.Duration.ofMinutes(1));
        var job = f.job();
        f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, job));

        var closed = f.edits.closed(PR);

        assertThat(closed)
                .extracting(c -> c.edit().id())
                .containsExactlyInAnyOrder(undone.id(), voided.id(), severity.id());
        assertThat(closed.getLast().edit()).isEqualTo(undone);
        assertThat(closed.getLast().state()).isEqualTo(dev.joao.skeptic.findings.edits.EditState.UNDONE);
        assertThat(closed.getLast().closedBy()).isEqualTo("maria");
        assertThat(closed.getLast().closedAt()).isEqualTo(java.time.Instant.parse("2026-03-10T10:01:00Z"));
        assertThat(closed.getLast().reason()).isEmpty();
        assertThat(closed.getLast().exportedBy()).isEmpty();
        var lapsed = closed.stream()
                .filter(c -> c.edit().id().equals(voided.id()))
                .findFirst()
                .orElseThrow();
        assertThat(lapsed.state()).isEqualTo(dev.joao.skeptic.findings.edits.EditState.REPLACED);
        assertThat(lapsed.reason()).hasValueSatisfying(r -> assertThat(r).contains("301-W2", "Fixed"));
        assertThat(lapsed.closedBy()).isEqualTo(job.value());
        assertThat(lapsed.closedAt()).isEqualTo(java.time.Instant.parse("2026-03-10T10:02:00Z"));
        assertThat(lapsed.exportedBy()).isEmpty();
        var exported = closed.stream()
                .filter(c -> c.edit().id().equals(severity.id()))
                .findFirst()
                .orElseThrow();
        assertThat(exported.state()).isEqualTo(dev.joao.skeptic.findings.edits.EditState.EXPORTED);
        assertThat(exported.exportedBy()).contains(job);
        assertThat(f.edits.closed(f.key("301-W2"))).containsExactly(lapsed);
        assertThat(f.edits.closed(dev.joao.skeptic.core.model.PrNumber.of(302))).isEmpty();
    }
}
