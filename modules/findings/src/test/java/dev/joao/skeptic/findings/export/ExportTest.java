package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * One test per edit kind and per export outcome (DESIGN §7.8). Exports are linted with {@link DocumentedRulesLint},
 * which accepts the {@code human pass} kind as SKL-2 will.
 */
class ExportTest {
    @TempDir
    Path dir;

    private ExportFixture f;
    private final DocumentedRulesLint rules = new DocumentedRulesLint();

    private ExportFixture fixture() {
        f = new ExportFixture(dir);
        return f;
    }

    @AfterEach
    void close() {
        if (f != null) {
            f.close();
        }
    }

    private ExportResult export(ExportFixture f, JobId job) {
        return f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, job));
    }

    private static ExportResult.Exported exported(ExportResult result) {
        assertThat(result).isInstanceOf(ExportResult.Exported.class);
        return (ExportResult.Exported) result;
    }

    private String state(PendingEdit edit) {
        return f.jdbc()
                .sql("SELECT state FROM pending_edit WHERE id = ?")
                .param(edit.id().value())
                .query(String.class)
                .single();
    }

    @Test
    void aVoidedFindingLeavesFindingsAndIsLoggedVoidedWithItsReason() {
        ExportFixture f = fixture();
        FindingKey w1 = f.key("301-W1");
        PendingEdit edit = recorded(f.edits.voidFinding(w1, "The cache is rebuilt on every deploy", "joao"));
        JobId job = f.job();

        ExportResult.Exported result = exported(export(f, job));

        String text = f.fileText();
        assertThat(text).doesNotContain("##### 301-W1");
        assertThat(text).contains("| 301-W1 | Voided | Voided by the reviewer: The cache is rebuilt on every deploy |");
        assertThat(result.edits()).containsExactly(edit.id());
        assertThat(f.column(w1, "status")).contains("VOIDED");
        assertThat(state(edit)).isEqualTo("EXPORTED");
        assertThat(f.jdbc()
                        .sql("SELECT exported_by_job FROM pending_edit WHERE id = ?")
                        .param(edit.id().value())
                        .query(String.class)
                        .single())
                .isEqualTo(job.value());
        assertThat(f.jdbc()
                        .sql(
                                "SELECT disposition FROM disposition WHERE file_id = '301-W1' AND job_id = ? AND merged = 1")
                        .param(job.value())
                        .query(String.class)
                        .single())
                .isEqualTo("VOIDED");
        assertThat(f.edits.pending(PR)).isEmpty();
    }

    @Test
    void aSeverityChangeKeepsTheIdAndSectionAndIsLoggedAsARow() {
        ExportFixture f = fixture();
        FindingKey w2 = f.key("301-W2");
        recorded(f.edits.changeSeverity(w2, Severity.BLOCKER, "joao"));

        exported(export(f, f.job()));

        String text = f.fileText();
        assertThat(text).contains("##### 301-W2 - Cache is unbounded");
        assertThat(text).doesNotContain("#### Blockers");
        assertThat(text).contains("- **Severity:** Blocker (changed from Warning on 2026-03-10)");
        assertThat(text)
                .contains("| 301-W2 | Open | Severity changed from Warning to Blocker: Changed by the reviewer |");
        assertThat(f.column(w2, "current_severity")).contains("BLOCKER");
    }

    @Test
    void aTextEditReplacesOnlyTheFieldsItNamesAndTheRestOfTheFileIsKept() {
        ExportFixture f = fixture();
        FindingKey w1 = f.key("301-W1");
        recorded(f.edits.editText(
                w1,
                new EditPayload.Text(
                        Optional.of("Cache entries never expire"),
                        Optional.empty(),
                        Optional.of("Nothing evicts an entry once loaded."),
                        Optional.empty(),
                        Optional.empty()),
                "joao"));

        exported(export(f, f.job()));

        String text = f.fileText();
        assertThat(text).contains("""
                        ##### 301-W1 - Cache entries never expire
                        - **Where:** `src/main/java/io/example/settings/SettingsCache.java:20-28`
                        - **Raised:** 2026-03-01 · **Status:** Open
                        - **What:** Nothing evicts an entry once loaded.
                        - **Failure:** A tenant that changes a setting keeps the old value until the next deploy.
                        """);
        assertThat(text).contains("| 301-W1 | Open | Text edited by the reviewer |");
        assertThat(f.column(w1, "title")).contains("Cache entries never expire");
        // Everything before the Findings section and the earlier log entries are byte for byte the same
        String original = f.fixtureText();
        assertThat(text).startsWith(original.substring(0, original.indexOf("##### 301-W1")));
        assertThat(text).endsWith(original.substring(original.indexOf("### 2026-03-03 - re-review")));
    }

    @Test
    void anAddedFindingGetsTheNextFreeIdForItsLetterAtExport() {
        ExportFixture f = fixture();
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        assertThat(f.column(add.finding(), "file_id")).isEmpty();

        ExportResult.Exported result = exported(export(f, f.job()));

        // 301-W3 is only in the log, so the next W is 4 (R042)
        FindingFileId w4 = FindingFileId.parse("301-W4").orElseThrow();
        assertThat(result.newIds()).containsEntry(add.finding(), w4);
        String text = f.fileText();
        assertThat(text).contains("##### 301-W4 - Loader reads twice");
        assertThat(text).contains("- **Where:** `src/main/java/io/example/settings/SettingsCache.java:5-6`");
        assertThat(text).contains("| 301-W4 | Open | Raised by the reviewer in Skeptic |");
        assertThat(f.column(add.finding(), "file_id")).contains("301-W4");
        assertThat(f.column(add.finding(), "status")).contains("OPEN");
        assertThat(f.column(add.finding(), "origin")).contains("HUMAN");
    }

    @Test
    void anAcceptedDraftIsWrittenWithTheNextFreeIdAndAnAgentNumberedDraftGivesTheIdUp() {
        ExportFixture f = fixture();
        FindingKey accepted = f.draft("301-S7", Severity.SUGGESTION, "Agent title");
        FindingKey other = f.draft("301-S2", Severity.SUGGESTION, "Another draft");
        recorded(f.edits.accept(accepted, ExportFixture.text("Settings are read twice"), "joao"));

        ExportResult.Exported result = exported(export(f, f.job()));

        assertThat(result.newIds())
                .containsEntry(accepted, FindingFileId.parse("301-S2").orElseThrow());
        assertThat(f.fileText()).contains("##### 301-S2 - Settings are read twice");
        assertThat(f.fileText()).contains("| 301-S2 | Open | Accepted by the reviewer from the agent's draft |");
        assertThat(f.column(accepted, "file_id")).contains("301-S2");
        assertThat(f.column(accepted, "status")).contains("OPEN");
        assertThat(f.column(other, "file_id")).isEmpty();
        assertThat(f.column(other, "status")).contains("DRAFT");
    }

    @Test
    void theLogEntryIsAHumanPassWithARowForEveryIdClosedOnesIncluded() {
        ExportFixture f = fixture();
        recorded(f.edits.voidFinding(f.key("301-S1"), "Strings are fine here", "joao"));

        exported(export(f, f.job()));

        String text = f.fileText();
        assertThat(text).contains("### 2026-03-10 - human pass @ `3333333333` (skill 2026-09-09) - Request Changes");
        assertThat(text).contains("| 301-W1 | Open | No change in this pass |");
        assertThat(text).contains("| 301-W2 | Open | No change in this pass |");
        assertThat(text).contains("| 301-W3 | Fixed | No change in this pass |");
        assertThat(text).contains("Edits the reviewer made in Skeptic: 1 finding voided.");
        assertThat(DocumentedRulesLint.check(text, PR)).isEmpty();
        // Newest first: the human pass sits above the re-review
        assertThat(text.indexOf("human pass")).isLessThan(text.indexOf("- re-review @"));
    }

    @Test
    void aHumanPassKeepsTheVerdictEvenWhenItClosesEveryFindingThatJustifiedIt() {
        // Wave M2b review, E-7: the rule chosen. A human pass reviews no code, so the verdict stays the last review's
        // until the next review decides it again
        ExportFixture f = fixture();
        recorded(f.edits.voidFinding(f.key("301-W1"), "Stale settings are acceptable here", "joao"));
        recorded(f.edits.voidFinding(f.key("301-W2"), "Few tenants", "joao"));

        exported(export(f, f.job()));

        String text = f.fileText();
        assertThat(text).contains("| Verdict | Request Changes |");
        assertThat(text).contains("human pass @ `3333333333` (skill 2026-09-09) - Request Changes");
        assertThat(text).endsWith("**Request Changes.** 301-W1 serves stale settings.\n");
    }

    @Test
    void nothingPendingWritesNothing() {
        ExportFixture f = fixture();

        assertThat(export(f, f.job())).isEqualTo(new ExportResult.NothingPending(0));
        assertThat(f.fileText()).isEqualTo(f.fixtureText());
        assertThat(rules.seen).isEmpty();
    }

    @Test
    void editsOfADraftNobodyAcceptedWaitAndAreNotWritten() {
        ExportFixture f = fixture();
        FindingKey draft = f.draft("301-W9", Severity.WARNING, "Draft");
        PendingEdit edit = recorded(f.edits.changeSeverity(draft, Severity.NIT, "joao"));

        assertThat(export(f, f.job())).isEqualTo(new ExportResult.NothingPending(1));
        assertThat(state(edit)).isEqualTo("PENDING");
        assertThat(f.fileText()).isEqualTo(f.fixtureText());
    }

    @Test
    void aLintFailureWritesNothingAndTheEditsStayPending() {
        ExportFixture f = fixture();
        PendingEdit edit = recorded(f.edits.voidFinding(f.key("301-W1"), "Not a problem", "joao"));
        List<LintViolation> errors = List.of(LintViolation.of("R022", 1, "no row for 301-W1"));
        ExportLint failsTheExport = (file, pr, skill, previous) ->
                previous.isPresent() ? LintResult.failed(errors, "raw lint output") : LintResult.passed("ok");

        ExportResult result = f.exporter(failsTheExport).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isEqualTo(new ExportResult.LintFailed(errors, "raw lint output"));
        assertThat(f.fileText()).isEqualTo(f.fixtureText());
        assertThat(state(edit)).isEqualTo("PENDING");
        assertThat(f.column(f.key("301-W1"), "status")).contains("OPEN");
    }

    @Test
    void aLintFailingFileIsReadOnlyAndTheEditsStayPending(@TempDir Path other) {
        try (ExportFixture failing = new ExportFixture(other, ExportFixture.LINT_FAILING)) {
            PendingEdit edit = recorded(failing.edits.voidFinding(failing.key("301-W1"), "Not a problem", "joao"));
            DocumentedRulesLint lint = new DocumentedRulesLint();
            Exporter exporter = failing.exporter(lint);

            ExportResult result = exporter.export(ExportRequest.humanPass(PR, failing.reviewFile, failing.job()));

            assertThat(result).isInstanceOf(ExportResult.ReadOnly.class);
            assertThat(((ExportResult.ReadOnly) result).errors())
                    .extracting(LintViolation::ruleId)
                    .containsExactly("R030");
            assertThat(lint.seen).hasSize(1);
            assertThat(exporter.refusal(PR, failing.reviewFile)).contains(result);
            assertThat(failing.edits.pending(PR)).containsExactly(edit);
        }
    }

    @Test
    void aCleanFileHasNoRefusal() {
        ExportFixture f = fixture();
        assertThat(f.exporter(rules).refusal(PR, f.reviewFile)).isEmpty();
    }

    @Test
    void aFileChangedOnDiskDuringTheExportIsNeverOverwritten() {
        ExportFixture f = fixture();
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        String changed = f.fixtureText().replace("Cache the tenant settings", "Cache the tenant settings (edited)");
        // Someone saves the file while the export lints its result
        ExportLint editsTheFile = (file, pr, skill, previous) -> {
            if (previous.isPresent()) {
                write(f.reviewFile, changed);
            }
            return LintResult.passed("ok");
        };

        ExportResult result = f.exporter(editsTheFile).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.Conflict.class);
        assertThat(f.fileText()).isEqualTo(changed);
        assertThat(state(add)).isEqualTo("PENDING");
        assertThat(f.column(add.finding(), "file_id")).isEmpty();
        assertThat(f.column(add.finding(), "status")).contains("DRAFT");
    }

    @Test
    void aLinterThatCannotRunRefusesTheExport() {
        ExportFixture f = fixture();
        recorded(f.edits.voidFinding(f.key("301-W1"), "Not a problem", "joao"));
        ExportLint broken = (file, pr, skill, previous) -> LintResult.linterError("python3 not found");

        ExportResult result = f.exporter(broken).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.Refused.class);
        assertThat(f.fileText()).isEqualTo(f.fixtureText());
    }

    @Test
    void aMissingReviewFileRefusesTheExport() throws IOException {
        ExportFixture f = fixture();
        recorded(f.edits.voidFinding(f.key("301-W1"), "Not a problem", "joao"));
        Files.delete(f.reviewFile);

        assertThat(export(f, f.job())).isInstanceOf(ExportResult.Refused.class);
        assertThat(f.exporter(rules).refusal(PR, f.reviewFile)).get().isInstanceOf(ExportResult.Refused.class);
    }

    @Test
    void anEditOfAFindingALaterReviewRemovedLapsesAndWritesNothing() {
        ExportFixture f = fixture();
        PendingEdit edit = recorded(f.edits.changeSeverity(f.key("301-W1"), Severity.BLOCKER, "joao"));
        // A review removed 301-W1 from Findings since: the file no longer has it
        String without = f.fixtureText()
                .replaceAll("(?s)##### 301-W1.*?(?=##### 301-W2)", "")
                .replace(
                        "| 301-W1 | Open | Still no invalidation in `SettingsCache.java:20-28` |",
                        "| 301-W1 | Fixed | Gone |");
        write(f.reviewFile, without);

        ExportResult result = export(f, f.job());

        // Wave M2b review, W-2: the edit lapses rather than refusing every later export
        assertThat(result).isInstanceOf(ExportResult.NothingPending.class);
        assertThat(((ExportResult.NothingPending) result).lapsed())
                .singleElement()
                .satisfies(l -> assertThat(l.reason()).contains("301-W1 is no longer"));
        assertThat(state(edit)).isEqualTo("REPLACED");
        assertThat(f.fileText()).isEqualTo(without);
    }

    @Test
    void anExportedSeverityChangeSurvivesTheNextMerge() {
        ExportFixture f = fixture();
        FindingKey w2 = f.key("301-W2");
        recorded(f.edits.changeSeverity(w2, Severity.BLOCKER, "joao"));
        exported(export(f, f.job()));

        var view = ReviewFileParser.create()
                .parse(f.reviewFile)
                .file()
                .orElseThrow()
                .buildView();
        FindingsModule.merger(f.db.dataSource(), f.ids).mergeAndPersist(PR, view, f.job());

        assertThat(f.column(w2, "current_severity")).contains("BLOCKER");
    }

    @Test
    void anExportedHumanFindingStaysHumanThroughTheNextMerge() {
        ExportFixture f = fixture();
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        exported(export(f, f.job()));

        var view = ReviewFileParser.create()
                .parse(f.reviewFile)
                .file()
                .orElseThrow()
                .buildView();
        FindingsModule.merger(f.db.dataSource(), f.ids).mergeAndPersist(PR, view, f.job());

        assertThat(f.column(add.finding(), "origin")).contains("HUMAN");
        assertThat(f.column(add.finding(), "status")).contains("OPEN");
    }

    @Test
    void anUndoneEditIsNotExported() {
        ExportFixture f = fixture();
        PendingEdit edit = recorded(f.edits.voidFinding(f.key("301-W1"), "Not a problem", "joao"));
        recorded(f.edits.undo(edit.id(), "joao"));

        assertThat(export(f, f.job())).isEqualTo(new ExportResult.NothingPending(0));
    }

    private static void write(Path path, String text) {
        try {
            Files.writeString(path, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
