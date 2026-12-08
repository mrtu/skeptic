package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The Status line of a finding in the Findings section, which holds Open or Regressed only (R013). */
class SetStatusTest {

    @Test
    void changesOnlyTheStatusValue() {
        ReviewFile file = load(PR_201);

        ReviewFile edited = ReviewFileEditor.setStatus(file, id("201-W2"), Disposition.REGRESSED)
                .orElseThrow();

        String before = text(file);
        String line = "- **Raised:** 2026-02-02 · **Status:** Open\n- **What:** The refill";
        assertThat(before).containsOnlyOnce(line);
        assertThat(text(edited))
                .isEqualTo(before.replace(
                        line, "- **Raised:** 2026-02-02 · **Status:** Regressed\n- **What:** The refill"));
        assertThat(removed(file, edited)).singleElement().isInstanceOf(FindingBlock.class);
        assertThat(added(file, edited))
                .singleElement()
                .isInstanceOfSatisfying(
                        FindingBlock.class,
                        f -> assertThat(f.fields())
                                .containsEntry("Status", "Regressed")
                                .containsEntry("Raised", "2026-02-02"));
        assertThat(edited.buildView().findings().get(1).status()).contains("Regressed");
        assertStable(edited);
    }

    @Test
    void aStatusOnItsOwnLineIsReplacedToTheEndOfTheLine() {
        ReviewFile file = parse(source(PR_201)
                .replace(
                        "- **Raised:** 2026-02-02 · **Status:** Open\n- **What:** One static",
                        "- **Raised:** 2026-02-02\n- **Status:** Open (partly fixed)\n- **What:** One static"));

        ReviewFile edited =
                ReviewFileEditor.setStatus(file, id("201-W1"), Disposition.OPEN).orElseThrow();

        assertThat(text(edited)).contains("- **Raised:** 2026-02-02\n- **Status:** Open\n- **What:** One static");
    }

    @ParameterizedTest
    @EnumSource(
            value = Disposition.class,
            names = {"FIXED", "NOT_RELEVANT", "VOIDED"})
    void aClosedStatusIsRefused(Disposition status) {
        EditResult<ReviewFile> result = ReviewFileEditor.setStatus(load(PR_201), id("201-W1"), status);

        assertThat(result.reasons())
                .singleElement()
                .asString()
                .startsWith("R013: a finding in the Findings section is Open or Regressed, not " + status.label());
    }

    @Test
    void anUnknownIdOrMissingStatusIsRefused() {
        ReviewFile noStatus = parse(
                source(PR_201).replace(" · **Status:** Open\n- **What:** One static", "\n- **What:** One static"));

        assertThat(ReviewFileEditor.setStatus(load(PR_201), id("201-S9"), Disposition.OPEN)
                        .reasons())
                .containsExactly("no finding 201-S9 in the Findings section");
        assertThat(ReviewFileEditor.setStatus(noStatus, id("201-W1"), Disposition.OPEN)
                        .reasons())
                .containsExactly("finding 201-W1 has no Status field to update");
    }
}
