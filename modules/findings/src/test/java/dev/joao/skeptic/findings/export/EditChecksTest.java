package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.EditPayload;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Wave M2b review, E-3, E-4 and E-6. */
class EditChecksTest {
    @TempDir
    Path dir;

    private ExportFixture f;

    @AfterEach
    void close() {
        if (f != null) {
            f.close();
        }
    }

    private static EditPayload.Text title(String title) {
        return new EditPayload.Text(
                Optional.of(title), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }

    private static EditPayload.Text what(String what) {
        return new EditPayload.Text(
                Optional.empty(), Optional.empty(), Optional.of(what), Optional.empty(), Optional.empty());
    }

    @Test
    void anIdOnlyADraftHasIsNotAKnownId() {
        // E-3: the edit was recorded, then every export was refused until it was undone
        f = new ExportFixture(dir);
        f.draft("301-W9", Severity.WARNING, "Draft");

        EditOutcome outcome = f.edits.editText(f.key("301-W1"), title("Same root cause as 301-W9"), "joao");

        assertThat(outcome).isInstanceOfSatisfying(EditOutcome.Refused.class, r -> {
            assertThat(r.refusal()).isEqualTo(EditOutcome.Refusal.INVALID);
            assertThat(r.reasons()).anyMatch(s -> s.contains("301-W9 is not a finding of this PR"));
        });
        assertThat(recorded(f.edits.editText(f.key("301-W1"), title("Same root cause as 301-W2"), "joao")))
                .isNotNull();
    }

    @Test
    void aValueWithAMiddleDotIsRefusedAsItWouldNotReadBack() {
        // E-4: "first half · second half" read back as "first half", so the next edit left "second half" behind
        f = new ExportFixture(dir);

        EditOutcome outcome = f.edits.editText(f.key("301-W1"), what("first half · second half"), "joao");

        assertThat(outcome).isInstanceOfSatisfying(EditOutcome.Refused.class, r -> {
            assertThat(r.refusal()).isEqualTo(EditOutcome.Refusal.INVALID);
            assertThat(r.reasons()).anyMatch(s -> s.contains("·"));
        });
        var human = f.human(Severity.WARNING, "Loader reads twice");
        var dotted = new dev.joao.skeptic.findings.edits.HumanFinding(
                human.severity(),
                human.introduced(),
                new dev.joao.skeptic.findings.edits.FindingText(
                        human.text().title(),
                        human.text().where(),
                        "read · twice",
                        human.text().failure(),
                        human.text().rule()),
                human.location());
        assertThat(f.edits.add(PR, dotted, "joao")).isInstanceOf(EditOutcome.Refused.class);
        // A title and a void reason are not fields: a dot reads back there
        assertThat(recorded(f.edits.editText(f.key("301-W2"), title("Unbounded · grows"), "joao")))
                .isNotNull();
        assertThat(recorded(f.edits.voidFinding(f.key("301-W1"), "a · b", "joao")))
                .isNotNull();
    }

    @Test
    void anAgentsDispositionNeverReplacesTheReviewersRowOfTheSameJob() {
        // E-6: the review job exported a void of 301-W1, then the agent submitted a disposition for it
        f = new ExportFixture(dir);
        recorded(f.edits.voidFinding(f.key("301-W1"), "Not a problem", "joao"));
        JobId review = f.job();
        assertThat(f.exporter(new DocumentedRulesLint()).export(ExportRequest.humanPass(PR, f.reviewFile, review)))
                .isInstanceOf(ExportResult.Exported.class);
        var store = FindingsModule.store(f.db.dataSource(), f.git, f.git, f.ids);
        FindingFileId w1 = FindingFileId.parse("301-W1").orElseThrow();
        FindingFileId w2 = FindingFileId.parse("301-W2").orElseThrow();
        ReviewScope scope = new ReviewScope(review, PR, f.head(), f.head(), Set.of(w1, w2));

        SubmissionResult result = store.submissions()
                .submitDisposition(scope, new DispositionSubmission(w1, Disposition.FIXED, "the agent's view"));
        SubmissionResult other =
                store.submissions().submitDisposition(scope, new DispositionSubmission(w2, Disposition.FIXED, "fixed"));

        assertThat(result)
                .isInstanceOfSatisfying(
                        SubmissionResult.Rejected.class,
                        r -> assertThat(r.errors()).anyMatch(e -> e.contains("reviewer")));
        assertThat(other).isInstanceOf(SubmissionResult.Accepted.class);
        assertThat(f.jdbc()
                        .sql("SELECT disposition || ' ' || by || ' ' || merged FROM disposition"
                                + " WHERE file_id = '301-W1' AND job_id = ?")
                        .param(review.value())
                        .query(String.class)
                        .list())
                .isEqualTo(List.of("VOIDED human 1"));
    }

    @Test
    void anAgentDecidesAFindingTheReviewerOnlyRetitledOrReweighted() {
        // F13-6: the review job exported a retitle of 301-W1 and a severity change of 301-W2, which decide nothing,
        // then the review found both fixed
        f = new ExportFixture(dir);
        recorded(f.edits.editText(
                f.key("301-W1"),
                new EditPayload.Text(
                        Optional.of("Cache entries never expire"),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty()),
                "joao"));
        recorded(f.edits.changeSeverity(f.key("301-W2"), Severity.BLOCKER, "joao"));
        JobId review = f.job();
        assertThat(f.exporter(new DocumentedRulesLint()).export(ExportRequest.humanPass(PR, f.reviewFile, review)))
                .isInstanceOf(ExportResult.Exported.class);
        var store = FindingsModule.store(f.db.dataSource(), f.git, f.git, f.ids);
        FindingFileId w1 = FindingFileId.parse("301-W1").orElseThrow();
        FindingFileId w2 = FindingFileId.parse("301-W2").orElseThrow();
        ReviewScope scope = new ReviewScope(review, PR, f.head(), f.head(), Set.of(w1, w2));

        SubmissionResult retitled =
                store.submissions().submitDisposition(scope, new DispositionSubmission(w1, Disposition.FIXED, "fixed"));
        SubmissionResult reweighted =
                store.submissions().submitDisposition(scope, new DispositionSubmission(w2, Disposition.FIXED, "fixed"));

        assertThat(retitled).isInstanceOf(SubmissionResult.Accepted.class);
        assertThat(reweighted).isInstanceOf(SubmissionResult.Accepted.class);
        assertThat(f.jdbc()
                        .sql("SELECT file_id || ' ' || disposition || ' ' || COALESCE(by, 'agent') FROM disposition"
                                + " WHERE job_id = ? ORDER BY file_id")
                        .param(review.value())
                        .query(String.class)
                        .list())
                .isEqualTo(List.of("301-W1 FIXED agent", "301-W2 FIXED agent"));
    }
}
