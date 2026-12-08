package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.reviewfile.MetadataBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.SectionBlock;
import org.junit.jupiter.api.Test;

/** A human pass can change the verdict, and the metadata row and the Verdict section move together (Fable M2a X-2). */
class SetVerdictTest {

    @Test
    void setsTheRowAndTheSectionTogether() {
        ReviewFile file = load(PR_201);

        ReviewFile edited = ReviewFileEditor.setVerdict(
                        file, Verdict.APPROVE, "201-W1 was voided, nothing else blocks.")
                .orElseThrow();

        String before = text(file);
        String expected = before.replace("| Verdict | Request Changes |", "| Verdict | Approve |")
                .replace(
                        "**Request Changes.** 201-W1 lets one tenant starve the others.",
                        "**Approve.** 201-W1 was voided, nothing else blocks.");
        assertThat(text(edited)).isEqualTo(expected);
        assertThat(edited.buildView().metadata().orElseThrow().verdict()).contains("Approve");
        assertThat(edited.buildView().verdict()).contains("**Approve.** 201-W1 was voided, nothing else blocks.");
        assertThat(removed(file, edited))
                .hasSize(2)
                .anySatisfy(b -> assertThat(b).isInstanceOf(MetadataBlock.class))
                .anySatisfy(b -> assertThat(b).isInstanceOf(SectionBlock.class));
        assertStable(edited);
    }

    @Test
    void theSectionKeepsItsSpacingWhenItIsNotLast() {
        ReviewFile file = parse(source(PR_201) + "\n## Appendix\n\nMore.\n");

        ReviewFile edited = ReviewFileEditor.setVerdict(file, Verdict.NEEDS_DISCUSSION, "Ask the team.")
                .orElseThrow();

        assertThat(text(edited))
                .endsWith("## Verdict\n\n**Needs Discussion.** Ask the team.\n\n## Appendix\n\nMore.\n");
        assertStable(edited);
    }

    @Test
    void aMissingSectionOrRowOrABadReasonIsRefused() {
        ReviewFile noSection = parse(source(PR_201).replace("## Verdict\n", "## Conclusion\n"));
        ReviewFile noRow = parse(source(PR_201).replace("| Verdict | Request Changes |\n", ""));

        assertThat(ReviewFileEditor.setVerdict(noSection, Verdict.APPROVE, "ok").reasons())
                .containsExactly("the file has no Verdict section");
        assertThat(ReviewFileEditor.setVerdict(noRow, Verdict.APPROVE, "ok").reasons())
                .containsExactly("the metadata table has no 'Verdict' row");
        assertThat(ReviewFileEditor.setVerdict(load(PR_201), Verdict.APPROVE, "two\n## Injected")
                        .reasons())
                .containsExactly("the justification must be one line without control characters");
        assertThat(ReviewFileEditor.setVerdict(load(PR_201), Verdict.APPROVE, " ")
                        .reasons())
                .containsExactly("the justification is blank");
    }

    @Test
    void twoVerdictSectionsAreRefused() {
        ReviewFile file = parse(source(PR_201) + "\n### Verdict\n\nAgain.\n");

        assertThat(ReviewFileEditor.setVerdict(file, Verdict.APPROVE, "ok").reasons())
                .containsExactly("the file has 2 Verdict sections");
    }
}
