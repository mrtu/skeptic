package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.Promoter;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.internal.export.PrLocks;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The staged file's hash is recorded before the promotion, so an export that died between writing the file and
 * committing the store is completed by the next one, not written twice (wave M2b review, E-5).
 */
class ExportCrashTest {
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

    /** Promotes, then fails as a process killed before the commit would: the store rolls back. */
    private static final class DiesAfterPromoting implements Promoter {
        @Override
        public PromotionResult promote(byte[] staged, Path target, Optional<byte[]> previousBytes) {
            FindingsModule.promoter().promote(staged, target, previousBytes);
            throw new IllegalStateException("killed after the rename");
        }
    }

    private String state(PendingEdit edit) {
        return f.jdbc()
                .sql("SELECT state FROM pending_edit WHERE id = ?")
                .param(edit.id().value())
                .query(String.class)
                .single();
    }

    @Test
    void anExportThatDiedAfterPromotingIsCompletedByTheNextOneAndWritesNothingTwice() {
        f = new ExportFixture(dir);
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        PendingEdit voided = recorded(f.edits.voidFinding(f.key("301-S1"), "Strings are fine", "joao"));
        JobId first = f.job();
        assertThatThrownBy(() -> f.exporter(rules, new PrLocks(), new DiesAfterPromoting())
                        .export(ExportRequest.humanPass(PR, f.reviewFile, first)))
                .hasMessageContaining("killed");
        String promoted = f.fileText();
        assertThat(promoted).contains("##### 301-W4 - Loader reads twice").doesNotContain("##### 301-S1");
        assertThat(state(add)).isEqualTo("PENDING");

        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.Exported.class);
        assertThat(((ExportResult.Exported) result).edits()).containsExactlyInAnyOrder(add.id(), voided.id());
        assertThat(f.fileText()).isEqualTo(promoted);
        assertThat(state(add)).isEqualTo("EXPORTED");
        assertThat(state(voided)).isEqualTo("EXPORTED");
        assertThat(f.jdbc()
                        .sql("SELECT exported_by_job FROM pending_edit WHERE id = ?")
                        .param(add.id().value())
                        .query(String.class)
                        .single())
                .isEqualTo(first.value());
        assertThat(f.column(add.finding(), "file_id")).contains("301-W4");
        assertThat(f.column(f.key("301-S1"), "status")).contains("VOIDED");
        assertThat(f.edits.pending(PR)).isEmpty();
    }

    @Test
    void anAttemptWhosePromotionNeverHappenedIsDroppedAndTheEditsAreExportedNormally() {
        f = new ExportFixture(dir);
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        Promoter diesBefore = (staged, target, previous) -> {
            throw new IllegalStateException("killed before the rename");
        };
        assertThatThrownBy(() -> f.exporter(rules, new PrLocks(), diesBefore)
                        .export(ExportRequest.humanPass(PR, f.reviewFile, f.job())))
                .hasMessageContaining("killed");
        assertThat(f.fileText()).isEqualTo(f.fixtureText());

        JobId second = f.job();
        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, second));

        assertThat(result).isInstanceOf(ExportResult.Exported.class);
        assertThat(f.fileText()).containsOnlyOnce("Loader reads twice");
        assertThat(f.jdbc()
                        .sql("SELECT exported_by_job FROM pending_edit WHERE id = ?")
                        .param(add.id().value())
                        .query(String.class)
                        .single())
                .isEqualTo(second.value());
    }

    @Test
    void anAttemptThatLeftStagedKeepsNoCopyOfTheFile() {
        // Wave M3b review, smaller: a copy of the review file per attempt, never pruned. Only a STAGED attempt needs
        // its bytes, to tell whether it promoted
        f = new ExportFixture(dir);
        f.add(Severity.WARNING, "Loader reads twice");
        JobId crashed = f.job();
        assertThatThrownBy(() -> f.exporter(rules, new PrLocks(), new DiesAfterPromoting())
                        .export(ExportRequest.humanPass(PR, f.reviewFile, crashed)))
                .hasMessageContaining("killed");
        assertThat(copies(crashed)).as("a staged attempt keeps both").isEqualTo(2);
        f.add(Severity.NIT, "Names are long");
        JobId next = f.job();

        assertThat(f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, next)))
                .isInstanceOf(ExportResult.Exported.class);

        assertThat(attempt(crashed)).isEqualTo("DONE");
        assertThat(attempt(next)).isEqualTo("DONE");
        assertThat(copies(crashed)).isZero();
        assertThat(copies(next)).isZero();
    }

    /** How many copies of the review file the attempt keeps: the file it read and the one it staged. */
    private int copies(JobId job) {
        return f.jdbc()
                .sql("SELECT (CASE WHEN length(previous) > 0 THEN 1 ELSE 0 END)"
                        + " + (CASE WHEN staged IS NOT NULL THEN 1 ELSE 0 END) FROM export_attempt WHERE job_id = ?")
                .param(job.value())
                .query(Integer.class)
                .single();
    }

    private String attempt(JobId job) {
        return f.jdbc()
                .sql("SELECT state FROM export_attempt WHERE job_id = ?")
                .param(job.value())
                .query(String.class)
                .single();
    }

    private String exportedBy(PendingEdit edit) {
        return f.jdbc()
                .sql("SELECT exported_by_job FROM pending_edit WHERE id = ?")
                .param(edit.id().value())
                .query(String.class)
                .single();
    }

    @Test
    void anEditChangedAfterTheCrashIsExportedOnTopOfTheCompletedAttemptAndNothingIsWrittenTwice() {
        f = new ExportFixture(dir);
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        PendingEdit severity = recorded(f.edits.changeSeverity(f.key("301-W1"), Severity.BLOCKER, "joao"));
        JobId first = f.job();
        assertThatThrownBy(() -> f.exporter(rules, new PrLocks(), new DiesAfterPromoting())
                        .export(ExportRequest.humanPass(PR, f.reviewFile, first)))
                .hasMessageContaining("killed");
        assertThat(f.fileText())
                .contains("##### 301-W4 - Loader reads twice")
                .contains("Severity changed from Warning to Blocker");
        // Both edits still show as pending, so the user changes the severity again
        PendingEdit again = recorded(f.edits.changeSeverity(f.key("301-W1"), Severity.NIT, "joao"));
        assertThat(state(severity)).isEqualTo("REPLACED");

        JobId second = f.job();
        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, second));

        assertThat(result).isInstanceOf(ExportResult.Exported.class);
        assertThat(((ExportResult.Exported) result).edits()).contains(add.id(), again.id());
        assertThat(f.fileText())
                .containsOnlyOnce("Loader reads twice")
                .doesNotContain("301-W5")
                .containsOnlyOnce("Severity changed from Warning to Blocker")
                .contains("Severity changed from Blocker to Nit");
        assertThat(attempt(first)).isEqualTo("DONE");
        assertThat(state(add)).isEqualTo("EXPORTED");
        assertThat(exportedBy(add)).isEqualTo(first.value());
        assertThat(state(again)).isEqualTo("EXPORTED");
        assertThat(exportedBy(again)).isEqualTo(second.value());
        assertThat(f.column(add.finding(), "file_id")).contains("301-W4");
        assertThat(f.column(f.key("301-W1"), "current_severity")).contains("NIT");
        assertThat(f.edits.pending(PR)).isEmpty();
    }

    @Test
    void anAttemptIsCompletedEvenWhenEveryEditOfItWasUndoneAndNothingElseIsPending() {
        // Wave M3 review, F16-4: recovery runs before the "nothing pending" answer
        f = new ExportFixture(dir);
        PendingEdit voided = recorded(f.edits.voidFinding(f.key("301-S1"), "Strings are fine", "joao"));
        JobId first = f.job();
        assertThatThrownBy(() -> f.exporter(rules, new PrLocks(), new DiesAfterPromoting())
                        .export(ExportRequest.humanPass(PR, f.reviewFile, first)))
                .hasMessageContaining("killed");
        assertThat(f.fileText()).doesNotContain("##### 301-S1");
        f.edits.undo(voided.id(), "joao");
        assertThat(f.edits.pending(PR)).isEmpty();

        f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(attempt(first)).isEqualTo("DONE");
        assertThat(f.column(f.key("301-S1"), "status")).contains("VOIDED");
    }

    @Test
    void anAttemptPromotedThenChangedOnDiskIsCompletedAndItsAddIsNotWrittenTwice() throws java.io.IOException {
        // Wave M3 review, F16-4: only a file that still has the bytes the attempt read means it never promoted
        f = new ExportFixture(dir);
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        JobId first = f.job();
        assertThatThrownBy(() -> f.exporter(rules, new PrLocks(), new DiesAfterPromoting())
                        .export(ExportRequest.humanPass(PR, f.reviewFile, first)))
                .hasMessageContaining("killed");
        String promoted = f.fileText();
        assertThat(promoted).contains("##### 301-W4 - Loader reads twice");
        // The user touched the file by hand after the crash
        java.nio.file.Files.writeString(f.reviewFile, promoted.replace("Cache the tenant settings", "Cache settings"));
        PendingEdit severity = recorded(f.edits.changeSeverity(f.key("301-W1"), Severity.BLOCKER, "joao"));

        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.Exported.class);
        assertThat(f.fileText())
                .containsOnlyOnce("Loader reads twice")
                .doesNotContain("301-W5")
                .contains("Severity changed from Warning to Blocker");
        assertThat(attempt(first)).isEqualTo("DONE");
        assertThat(exportedBy(add)).isEqualTo(first.value());
        assertThat(state(severity)).isEqualTo("EXPORTED");
        assertThat(f.column(add.finding(), "file_id")).contains("301-W4");
    }

    @Test
    void anAttemptThatNeverPromotedAndWhoseFileChangedSinceIsDroppedOnlyWhenItsEntryIsNotThere()
            throws java.io.IOException {
        f = new ExportFixture(dir);
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        JobId first = f.job();
        Promoter diesBefore = (staged, target, previous) -> {
            throw new IllegalStateException("killed before the rename");
        };
        assertThatThrownBy(() -> f.exporter(rules, new PrLocks(), diesBefore)
                        .export(ExportRequest.humanPass(PR, f.reviewFile, first)))
                .hasMessageContaining("killed");
        java.nio.file.Files.writeString(
                f.reviewFile, f.fixtureText().replace("Cache the tenant settings", "Cache settings"));

        JobId second = f.job();
        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, second));

        assertThat(result).isInstanceOf(ExportResult.Exported.class);
        assertThat(attempt(first)).isEqualTo("ABANDONED");
        assertThat(f.fileText()).containsOnlyOnce("Loader reads twice");
        assertThat(exportedBy(add)).isEqualTo(second.value());
    }

    @Test
    void theIdsAnAttemptGaveAreStoredAsItGaveThemWhenAnEarlierAddWasUndoneSince() {
        // Wave M3 review, F16-4: rebuilt without the undone add, the second add would take the first one's id
        f = new ExportFixture(dir);
        PendingEdit firstAdd = f.add(Severity.WARNING, "Loader reads twice");
        PendingEdit secondAdd = f.add(Severity.WARNING, "Loader never closes");
        JobId first = f.job();
        assertThatThrownBy(() -> f.exporter(rules, new PrLocks(), new DiesAfterPromoting())
                        .export(ExportRequest.humanPass(PR, f.reviewFile, first)))
                .hasMessageContaining("killed");
        assertThat(f.fileText())
                .contains("##### 301-W4 - Loader reads twice")
                .contains("##### 301-W5 - Loader never closes");
        f.edits.undo(firstAdd.id(), "joao");

        f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(attempt(first)).isEqualTo("DONE");
        assertThat(f.column(secondAdd.finding(), "file_id")).contains("301-W5");
    }

    @Test
    void anAttemptWhoseEditWasUndoneAfterTheCrashIsStillCompletedNotAbandoned() {
        f = new ExportFixture(dir);
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        PendingEdit voided = recorded(f.edits.voidFinding(f.key("301-S1"), "Strings are fine", "joao"));
        JobId first = f.job();
        assertThatThrownBy(() -> f.exporter(rules, new PrLocks(), new DiesAfterPromoting())
                        .export(ExportRequest.humanPass(PR, f.reviewFile, first)))
                .hasMessageContaining("killed");
        String promoted = f.fileText();
        f.edits.undo(voided.id(), "joao");

        ExportResult result = f.exporter(rules).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));

        assertThat(result).isInstanceOf(ExportResult.Exported.class);
        assertThat(f.fileText()).isEqualTo(promoted);
        assertThat(attempt(first)).isEqualTo("DONE");
        assertThat(exportedBy(add)).isEqualTo(first.value());
        assertThat(f.column(f.key("301-S1"), "status")).contains("VOIDED");
        assertThat(f.edits.pending(PR)).isEmpty();
    }
}
