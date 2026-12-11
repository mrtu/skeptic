package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.internal.edits.HumanTextInverse;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The checks every inverse edit passes, a rollback's or a reopen's, the same as the user's own edit of the kind (THR
 * review T2-3, X-2): one line, no field marker, no unknown id, bounded.
 */
class RollbackTextChecksTest {
    private static final PrNumber PR = PrNumber.of(301);
    private static final Set<String> KNOWN = Set.of("301-W1", "301-S1");

    private static List<String> text(String field, String value) {
        Optional<String> v = Optional.of(value);
        Optional<String> none = Optional.empty();
        EditPayload.Text t = switch (field) {
            case "title" -> new EditPayload.Text(v, none, none, none, none);
            case "Where" -> new EditPayload.Text(none, v, none, none, none);
            case "What" -> new EditPayload.Text(none, none, v, none, none);
            case "Failure" -> new EditPayload.Text(none, none, none, v, none);
            default -> new EditPayload.Text(none, none, none, none, v);
        };
        return HumanTextInverse.check(PR, t, KNOWN);
    }

    @Test
    void eachFieldOfATextEditIsOneLineWithoutAMarkerAndBounded() {
        assertThat(text("title", "X\n- **Where:** Evil.java:1")).contains("the title must be one line");
        assertThat(text("Where", "A.java:1\rB")).contains("Where must be one line");
        assertThat(text("What", "Looks fixed **Status:** Fixed"))
                .singleElement()
                .asString()
                .startsWith("What has a field marker");
        assertThat(text("Failure", "x".repeat(PendingEdits.FIELD_MAX + 1)))
                .containsExactly("Failure is longer than " + PendingEdits.FIELD_MAX + " characters: it has "
                        + (PendingEdits.FIELD_MAX + 1));
        assertThat(text("Rule", "a · b")).singleElement().asString().startsWith("Rule has a ·");
        assertThat(text("title", "t".repeat(PendingEdits.TITLE_MAX + 1))).hasSize(1);
        assertThat(text("title", "A clean title, about 301-W1")).isEmpty();
    }

    @Test
    void anIdTheReviewFileCannotLogIsRefusedInAnyField() {
        assertThat(text("What", "Same as 301-W9."))
                .containsExactly("301-W9 is not a finding of this PR: the review file would need a log row for it");
        assertThat(text("title", "Like 999-W1"))
                .containsExactly("999-W1 is a finding of another PR: the review file would need a log row for it");
        assertThat(HumanTextInverse.check(PR, new EditPayload.VoidFinding("Reverted, see 301-B4"), KNOWN))
                .containsExactly("301-B4 is not a finding of this PR: the review file would need a log row for it");
    }

    @Test
    void aReopensTextMayHaveABlankTitleButNotABrokenField() {
        FindingText clean = new FindingText("", "`A.java:1`", "w", Optional.of("f"), "r");
        FindingText broken = new FindingText("", "`A.java:1`", "w\n- **Status:** Fixed", Optional.of("f"), "r");

        assertThat(HumanTextInverse.check(PR, EditPayload.Accept.reopen(clean, "Reverted"), KNOWN))
                .isEmpty();
        assertThat(HumanTextInverse.check(PR, EditPayload.Accept.reopen(broken, "Reverted"), KNOWN))
                .contains("What must be one line");
        assertThat(HumanTextInverse.check(PR, EditPayload.Accept.reopen(clean, "Re\nverted"), KNOWN))
                .containsExactly("the reopen's reason must be one line");
    }

    @Test
    void aVoidReasonIsOneLineAndASeverityChangeHasNoText() {
        assertThat(HumanTextInverse.check(PR, new EditPayload.VoidFinding("a\nb"), KNOWN))
                .containsExactly("the reason must be one line");
        assertThat(HumanTextInverse.check(PR, new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT), KNOWN))
                .isEmpty();
    }

    @Test
    void aStoredBlockIsBoundedHasNoControlCharacterAndNamesOnlyKnownIds() {
        String block = "##### 301-S1 - T\n- **What:** w\n\tindented\r\n";

        assertThat(HumanTextInverse.checkBlock(PR, block, KNOWN)).isEmpty();
        assertThat(HumanTextInverse.checkBlock(PR, block + "\u0000", KNOWN))
                .containsExactly("it has a control character");
        assertThat(HumanTextInverse.checkBlock(PR, block + "see 301-N2", KNOWN))
                .containsExactly("301-N2 is not a finding of this PR: the review file would need a log row for it");
        assertThat(HumanTextInverse.checkBlock(PR, "x".repeat(HumanTextInverse.BLOCK_MAX + 1), KNOWN))
                .containsExactly("it is longer than " + HumanTextInverse.BLOCK_MAX + " characters: it has "
                        + (HumanTextInverse.BLOCK_MAX + 1));
    }
}
