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
        assertThat(rules.seen).isEmpty();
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
}
