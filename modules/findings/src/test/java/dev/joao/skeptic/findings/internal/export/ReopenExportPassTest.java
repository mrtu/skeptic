package dev.joao.skeptic.findings.internal.export;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.export.DocumentedRulesLint;
import dev.joao.skeptic.findings.export.ExportResult;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileWriter;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * What the export pass writes for a reopen and the text the user did not type (FIX-34): the section of the id's letter
 * (T2-1), the stored text through the user's checks (T2-3), a void of the finding lapsing rather than marked exported
 * (T2-6), and field values that are one line (T2-3).
 */
class ReopenExportPassTest {
    private static final FindingKey KEY = FindingKey.of("01JF0000000000000000000001");
    private static final FindingFileId W2 = FindingFileId.parse("100-W2").orElseThrow();
    private static final FindingFileId W1 = FindingFileId.parse("100-W1").orElseThrow();
    private static final LocalDate TODAY = LocalDate.of(2026, 1, 4);

    private static ReviewFile base() {
        return ReviewFileParser.create()
                .parse(ReopenLintProbe.BASE.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow();
    }

    private static PendingEdit edit(String id, EditPayload payload) {
        return new PendingEdit(EditId.of(id), PrNumber.of(100), KEY, payload, "joao", Instant.EPOCH);
    }

    private static PendingEdit reopen(FindingText text) {
        return edit("01JF0000000000000000000002", EditPayload.Accept.reopen(text, "it is back"));
    }

    private static FindingText text(String what) {
        return new FindingText(
                "Second probe finding", "`src/Probe.java:2`", what, Optional.of("It fails."), "Correctness - probe");
    }

    private static ExportPass.Subject closed(Severity severity, Optional<String> block) {
        return new ExportPass.Subject(
                KEY,
                Optional.of(W2),
                FindingStatus.FIXED,
                "FILE",
                severity,
                "Second probe finding",
                Optional.of(LocalDate.of(2026, 1, 2)),
                block);
    }

    private static ExportPass.Outcome build(List<PendingEdit> edits, ExportPass.Subject subject) {
        return ExportPass.build(base(), edits, Map.of(KEY, subject), TODAY, LogEntryKind.HUMAN_PASS);
    }

    private static String written(ExportPass.Outcome outcome) {
        assertThat(outcome).as(outcome.toString()).isInstanceOf(ExportPass.Built.class);
        return new String(ReviewFileWriter.create().write(((ExportPass.Built) outcome).file()), StandardCharsets.UTF_8);
    }

    @Test
    void theProbeAsksAboutAReopenWhoseSeverityChangedAndItsFilePassesR014() {
        String probe = new String(ReopenLintProbe.reopenFile(), StandardCharsets.UTF_8);

        assertThat(probe).contains("#### Warnings (should fix)").doesNotContain("Blockers");
        assertThat(DocumentedRulesLint.check(probe, PrNumber.of(100))).isEmpty();
    }

    @Test
    void aReopenWithoutAStoredBlockGoesUnderItsLettersSectionWhateverItsSeverity() {
        String file = written(build(List.of(reopen(text("It is back."))), closed(Severity.NIT, Optional.empty())));

        assertThat(file)
                .contains("#### Warnings (should fix)")
                .contains("- **Rule:** Correctness - probe\n\n##### 100-W2 - Second probe finding\n")
                .doesNotContain("#### Nitpicks");
        assertThat(DocumentedRulesLint.check(file, PrNumber.of(100))).isEmpty();
    }

    @Test
    void aStoredBlockIsWrittenAsItIsWithStatusOpen() {
        String block = "##### 100-W2 - Second probe finding\n- **Where:** `src/Probe.java:2`\n"
                + "- **Raised:** 2026-01-02 · **Status:** Open\n- **What:** It reads `x` twice,\n"
                + "  then a third time.\n- **Failure:** It fails.\n- **Rule:** Correctness - probe\n";

        String file = written(build(List.of(reopen(text("ignored"))), closed(Severity.WARNING, Optional.of(block))));

        assertThat(file).contains(block).doesNotContain("ignored");
    }

    @Test
    void storedTextWithAFieldMarkerOrAnUnknownIdIsNotWritten() {
        ExportPass.Outcome marker = build(
                List.of(reopen(text("Looks fixed **Status:** Fixed"))), closed(Severity.WARNING, Optional.empty()));
        ExportPass.Outcome otherPr =
                build(List.of(reopen(text("Same as 999-W1."))), closed(Severity.WARNING, Optional.empty()));
        String injected = "##### 100-W2 - Second probe finding\n- **Where:** `src/Probe.java:2`\n"
                + "- **Raised:** 2026-01-02 · **Status:** Open\n- **What:** See 100-B7.\n- **Failure:** f\n"
                + "- **Rule:** r\n";
        ExportPass.Outcome unknownInBlock =
                build(List.of(reopen(text("x"))), closed(Severity.WARNING, Optional.of(injected)));
        ExportPass.Outcome control = build(
                List.of(reopen(text("x"))),
                closed(Severity.WARNING, Optional.of(injected.replace("See 100-B7.", "See \u0007."))));

        assertThat(marker)
                .isInstanceOfSatisfying(
                        ExportPass.Refused.class,
                        r -> assertThat(r.reasons())
                                .anySatisfy(reason -> assertThat(reason).contains("field marker")));
        assertThat(otherPr)
                .isInstanceOfSatisfying(
                        ExportPass.Refused.class,
                        r -> assertThat(r.reasons())
                                .anySatisfy(
                                        reason -> assertThat(reason).contains("999-W1 is a finding of another PR")));
        assertThat(unknownInBlock)
                .isInstanceOfSatisfying(
                        ExportPass.Refused.class,
                        r -> assertThat(r.reasons())
                                .anySatisfy(
                                        reason -> assertThat(reason).contains("100-B7 is not a finding of this PR")));
        assertThat(control)
                .isInstanceOfSatisfying(
                        ExportPass.Refused.class,
                        r -> assertThat(r.reasons())
                                .anySatisfy(reason -> assertThat(reason).contains("control character")));
    }

    @Test
    void aVoidOfAFindingTheExportReopensLapsesAndIsNotMarkedExported() {
        PendingEdit voided = edit("01JF0000000000000000000003", new EditPayload.VoidFinding("Not a problem"));
        PendingEdit back = reopen(text("It is back."));

        ExportPass.Outcome outcome = build(List.of(voided, back), closed(Severity.WARNING, Optional.empty()));

        assertThat(outcome).isInstanceOf(ExportPass.Built.class);
        ExportPass.Built built = (ExportPass.Built) outcome;
        assertThat(built.applied()).containsExactly(back.id());
        assertThat(built.lapsed())
                .extracting(ExportResult.Lapsed::edit, ExportResult.Lapsed::reason)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(
                        voided.id(), "100-W2 is reopened by this export, so this void lapsed"));
        assertThat(written(outcome)).contains("##### 100-W2");
    }

    @Test
    void aFieldOrTitleWithALineBreakIsNotWritten() {
        ReviewFile file = base();

        assertThat(FieldEditor.replace(file, W1, Optional.of("X\n- **Where:** Evil.java:1"), Map.of())
                        .reasons())
                .containsExactly("the title of 100-W1 is not one line");
        assertThat(FieldEditor.replace(file, W1, Optional.empty(), Map.of("What", "a\rb"))
                        .reasons())
                .containsExactly("What of 100-W1 is not one line");
        assertThat(FieldEditor.replace(file, W1, Optional.of("Fine\ttitle"), Map.of()))
                .isInstanceOf(dev.joao.skeptic.reviewfile.edit.EditResult.Applied.class);
    }
}
