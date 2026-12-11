package dev.joao.skeptic.findings.edits;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome.Refusal;
import dev.joao.skeptic.findings.export.ExportFixture;
import dev.joao.skeptic.findings.internal.AnchorRows;
import dev.joao.skeptic.findings.testing.History;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Each edit kind is stored as pending with who and when, can be undone, and is refused where the rules say. */
class PendingEditsTest {
    @TempDir
    Path dir;

    private ExportFixture f;
    private PendingEdits edits;

    @BeforeEach
    void setUp() {
        f = new ExportFixture(dir);
        edits = f.edits;
    }

    @AfterEach
    void close() {
        f.close();
    }

    private static Refusal refusal(EditOutcome outcome) {
        assertThat(outcome).isInstanceOf(EditOutcome.Refused.class);
        return ((EditOutcome.Refused) outcome).refusal();
    }

    private static String reasons(EditOutcome outcome) {
        return String.join("; ", ((EditOutcome.Refused) outcome).reasons());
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
    void anEditRecordsWhoAndWhenAndIsPending() {
        FindingKey w1 = f.key("301-W1");
        f.clock.advance(Duration.ofMinutes(5));

        PendingEdit edit = recorded(edits.voidFinding(w1, "  Not a problem  ", " joao "));

        assertThat(edit.by()).isEqualTo("joao");
        assertThat(edit.createdAt()).isEqualTo(Instant.parse("2026-03-10T10:05:00Z"));
        assertThat(edit.payload()).isEqualTo(new EditPayload.VoidFinding("Not a problem"));
        assertThat(edit.kind()).isEqualTo(EditKind.VOID);
        assertThat(edits.pending(PR)).containsExactly(edit);
        assertThat(edits.pending(w1)).containsExactly(edit);
    }

    @Test
    void voidIsForFindingsInTheFileOnceAndNeedsAReason() {
        FindingKey w1 = f.key("301-W1");
        assertThat(refusal(edits.voidFinding(w1, " ", "joao"))).isEqualTo(Refusal.INVALID);
        assertThat(refusal(edits.voidFinding(w1, "reason", " "))).isEqualTo(Refusal.INVALID);
        assertThat(refusal(edits.voidFinding(w1, "x".repeat(PendingEdits.REASON_MAX + 1), "joao")))
                .isEqualTo(Refusal.INVALID);
        recorded(edits.voidFinding(w1, "Not a problem", "joao"));
        assertThat(refusal(edits.voidFinding(w1, "Again", "joao"))).isEqualTo(Refusal.CONFLICT);
        FindingKey draft = f.draft("301-W9", Severity.WARNING, "Draft");
        assertThat(refusal(edits.voidFinding(draft, "reason", "joao"))).isEqualTo(Refusal.CONFLICT);
        History.seed(
                f.db.dataSource(),
                seeded -> seeded.sql("UPDATE finding SET status = 'FIXED' WHERE key = ?")
                        .param(f.key("301-W2").value())
                        .update());
        assertThat(refusal(edits.voidFinding(f.key("301-W2"), "reason", "joao")))
                .isEqualTo(Refusal.CONFLICT);
        assertThat(refusal(edits.voidFinding(FindingKey.of(f.ids.next()), "reason", "joao")))
                .isEqualTo(Refusal.NOT_FOUND);
    }

    @Test
    void aSeverityChangeReplacesTheEarlierOneAndRecordsWhereItStarted() {
        FindingKey w2 = f.key("301-W2");
        PendingEdit first = recorded(edits.changeSeverity(w2, Severity.BLOCKER, "joao"));
        PendingEdit second = recorded(edits.changeSeverity(w2, Severity.NIT, "joao"));

        assertThat(second.payload()).isEqualTo(new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        assertThat(edits.pending(w2)).containsExactly(second);
        assertThat(f.jdbc()
                        .sql("SELECT state FROM pending_edit WHERE id = ?")
                        .param(first.id().value())
                        .query(String.class)
                        .single())
                .isEqualTo("REPLACED");
        assertThat(refusal(edits.changeSeverity(w2, Severity.NIT, "joao"))).isEqualTo(Refusal.CONFLICT);
        assertThat(refusal(edits.changeSeverity(w2, Severity.WARNING, "joao"))).isEqualTo(Refusal.CONFLICT);
    }

    @Test
    void aTextEditKeepsTheFieldsALaterOneDoesNotChange() {
        FindingKey w1 = f.key("301-W1");
        recorded(edits.editText(w1, title("New title"), "joao"));
        PendingEdit second = recorded(edits.editText(w1, what("New what"), "joao"));

        assertThat(second.payload())
                .isEqualTo(new EditPayload.Text(
                        Optional.of("New title"),
                        Optional.empty(),
                        Optional.of("New what"),
                        Optional.empty(),
                        Optional.empty()));
        assertThat(edits.pending(w1)).containsExactly(second);
    }

    @Test
    void humanTextIsOneLineWithNoControlCharactersFieldMarkersOrForeignIds() {
        FindingKey w1 = f.key("301-W1");
        assertThat(reasons(edits.editText(w1, title("two\nlines"), "joao"))).contains("one line");
        assertThat(reasons(edits.editText(w1, title("separator here"), "joao"))).contains("one line");
        assertThat(reasons(edits.editText(w1, what("bell\u0007"), "joao"))).contains("control character");
        assertThat(reasons(edits.editText(w1, what("x · **Status:** Fixed"), "joao")))
                .contains("field marker");
        assertThat(reasons(edits.editText(w1, what("see **Status** here"), "joao")))
                .contains("field marker");
        assertThat(reasons(edits.editText(w1, title("Same as 17000-B2"), "joao")))
                .contains("another PR");
        assertThat(reasons(edits.editText(w1, title("Same as 301-B9"), "joao"))).contains("not a finding of this PR");
        assertThat(reasons(edits.editText(w1, title("x".repeat(PendingEdits.TITLE_MAX + 1)), "joao")))
                .contains("longer than");
        // An id the PR has, and bold text that is no field, are fine
        recorded(edits.editText(w1, what("Same root cause as 301-W2, **really**"), "joao"));
    }

    @Test
    void acceptIsForAnAgentDraftOnceWithAFailureOutsideNitpicks() {
        FindingKey draft = f.draft("301-W9", Severity.WARNING, "Draft");
        FindingText noFailure = new FindingText("t", "`A.java:1`", "what", Optional.empty(), "rule");
        assertThat(reasons(edits.accept(draft, noFailure, "joao"))).contains("R012");

        PendingEdit accept = recorded(edits.accept(draft, ExportFixture.text("Title"), "joao"));
        assertThat(accept.payload()).isEqualTo(new EditPayload.Accept(ExportFixture.text("Title")));

        assertThat(refusal(edits.accept(draft, ExportFixture.text("Title"), "joao")))
                .isEqualTo(Refusal.CONFLICT);
        assertThat(refusal(edits.accept(f.key("301-W1"), ExportFixture.text("Title"), "joao")))
                .isEqualTo(Refusal.CONFLICT);
        PendingEdit add = f.add(Severity.NIT, "Mine");
        assertThat(refusal(edits.accept(add.finding(), ExportFixture.text("Title"), "joao")))
                .isEqualTo(Refusal.CONFLICT);
    }

    @Test
    void addStoresAHumanDraftWithItsLinesAsTheStatedPrimaryAnchor() {
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");

        assertThat(add.kind()).isEqualTo(EditKind.ADD);
        assertThat(f.column(add.finding(), "origin")).contains("HUMAN");
        assertThat(f.column(add.finding(), "status")).contains("DRAFT");
        assertThat(f.column(add.finding(), "file_id")).isEmpty();
        var anchor = f.jdbc()
                .sql(
                        "SELECT quoted_sha256, role, derived, line_start, line_end FROM finding_anchor WHERE finding_key = ?")
                .param(add.finding().value())
                .query((rs, row) -> rs.getString(1) + " " + rs.getString(2) + " " + rs.getBoolean(3) + " "
                        + rs.getInt(4) + "-" + rs.getInt(5))
                .single();
        assertThat(anchor).isEqualTo(AnchorRows.sha256("line5\nline6") + " PRIMARY false 5-6");
        assertThat(FindingsModule.anchorStatuses(f.db.dataSource(), add.finding()))
                .containsExactly(Optional.empty());
    }

    @Test
    void addRefusesLinesThatDoNotExistAndAMissingFailure() {
        HumanFinding past = new HumanFinding(
                Severity.WARNING,
                Introduced.INTRODUCED,
                ExportFixture.text("t"),
                new HumanFinding.Location(f.head(), ExportFixture.CACHE, Side.HEAD, LineRange.of(40, 41)));
        assertThat(reasons(edits.add(PR, past, "joao"))).contains("does not exist");

        HumanFinding noFailure = new HumanFinding(
                Severity.SUGGESTION,
                Introduced.INTRODUCED,
                new FindingText("t", "`A.java:1`", "what", Optional.empty(), "rule"),
                past.location());
        assertThat(reasons(edits.add(PR, noFailure, "joao"))).contains("R012");
        assertThat(f.jdbc()
                        .sql("SELECT COUNT(*) FROM finding WHERE origin = 'HUMAN'")
                        .query(Integer.class)
                        .single())
                .isZero();

        HumanFinding nit = new HumanFinding(
                Severity.NIT,
                Introduced.INTRODUCED,
                new FindingText("t", "`A.java:1`", "what", Optional.empty(), "rule"),
                new HumanFinding.Location(f.head(), ExportFixture.CACHE, Side.HEAD, LineRange.of(40, 40)));
        recorded(edits.add(PR, nit, "joao"));
    }

    @Test
    void undoingAnAddRemovesTheFindingAndItsEdits() {
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        PendingEdit severity = recorded(edits.changeSeverity(add.finding(), Severity.NIT, "joao"));

        assertThat(edits.undo(add.id(), "joao")).isEqualTo(new EditOutcome.Recorded(add));

        assertThat(f.jdbc()
                        .sql("SELECT COUNT(*) FROM finding WHERE key = ?")
                        .param(add.finding().value())
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(f.jdbc()
                        .sql("SELECT COUNT(*) FROM finding_anchor WHERE finding_key = ?")
                        .param(add.finding().value())
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(edits.pending(PR)).isEmpty();
        assertThat(refusal(edits.undo(severity.id(), "joao"))).isEqualTo(Refusal.CONFLICT);
    }

    @Test
    void undoKeepsTheFindingAndRecordsWhoUndidIt() {
        FindingKey w1 = f.key("301-W1");
        PendingEdit edit = recorded(edits.editText(w1, title("New"), "joao"));

        recorded(edits.undo(edit.id(), "maria"));

        assertThat(edits.pending(w1)).isEmpty();
        assertThat(f.column(w1, "title")).contains("Cache is never invalidated");
        assertThat(f.jdbc()
                        .sql("SELECT state || ' ' || closed_by FROM pending_edit WHERE id = ?")
                        .param(edit.id().value())
                        .query(String.class)
                        .single())
                .isEqualTo("UNDONE maria");
        assertThat(refusal(edits.undo(edit.id(), "joao"))).isEqualTo(Refusal.CONFLICT);
        assertThat(refusal(edits.undo(EditId.of(f.ids.next()), "joao"))).isEqualTo(Refusal.NOT_FOUND);
    }

    @Test
    void aClosedFindingTakesNoEdit() {
        FindingKey w2 = f.key("301-W2");
        History.seed(
                f.db.dataSource(),
                seeded -> seeded.sql("UPDATE finding SET status = 'VOIDED' WHERE key = ?")
                        .param(w2.value())
                        .update());

        assertThat(refusal(edits.changeSeverity(w2, Severity.NIT, "joao"))).isEqualTo(Refusal.CONFLICT);
        assertThat(refusal(edits.editText(w2, title("x"), "joao"))).isEqualTo(Refusal.CONFLICT);
    }
}
