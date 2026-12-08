package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.SectionBlock;
import org.junit.jupiter.api.Test;

/** A finding whose disposition becomes Fixed, Not relevant or Voided leaves the Findings section (DESIGN §7.8). */
class RemoveFindingTest {

    @Test
    void removesOnlyTheFindingBlock() {
        ReviewFile file = load(PR_201);

        ReviewFile edited = ReviewFileEditor.removeFinding(file, id("201-W1")).orElseThrow();

        String before = text(file);
        int start = before.indexOf("##### 201-W1");
        int end = before.indexOf("##### 201-W2");
        assertThat(text(edited)).isEqualTo(before.substring(0, start) + before.substring(end));
        assertThat(removed(file, edited))
                .singleElement()
                .isInstanceOfSatisfying(
                        FindingBlock.class, f -> assertThat(f.id()).isEqualTo(id("201-W1")));
        assertThat(added(file, edited)).isEmpty();
        // The id stays in the log, which is why a later entry still needs a row for it
        assertThat(ReviewFileEditor.idsNeedingRows(edited)).contains(id("201-W1"));
        assertThat(ReviewFileEditor.findingIds(edited)).doesNotContain(id("201-W1"));
        assertStable(edited);
    }

    @Test
    void theLastFindingTakesItsSeverityHeadingWithIt() {
        ReviewFile file = load(PR_201);

        ReviewFile edited = ReviewFileEditor.removeFinding(file, id("201-N1")).orElseThrow();

        String before = text(file);
        int start = before.indexOf("#### Nitpicks");
        int end = before.indexOf("## Design notes");
        assertThat(text(edited)).isEqualTo(before.substring(0, start) + before.substring(end));
        assertThat(removed(file, edited))
                .hasSize(2)
                .first()
                .isInstanceOfSatisfying(
                        SectionBlock.class, s -> assertThat(s.heading()).isEqualTo("#### Nitpicks\n"));
        assertStable(edited);
    }

    @Test
    void aLastFieldThatWrapsOntoAnUnindentedLineGoesWhole() {
        // Wave M2b review, N12-4: the wrapped line was left under the section heading as a fragment
        ReviewFile file = parse(
                source(PR_201)
                        .replace(
                                "- **Rule:** Concurrency & Performance - monotonic clocks for intervals\n",
                                "- **Rule:** Concurrency & Performance - monotonic clocks\nfor intervals, as the guide says\n"));

        ReviewFile edited = ReviewFileEditor.removeFinding(file, id("201-W2")).orElseThrow();

        String text = text(edited);
        assertThat(text).doesNotContain("for intervals, as the guide says");
        assertThat(text).contains("Concurrency & Performance - per-tenant limits\n\n#### Suggestions");
        assertStable(edited);
    }

    @Test
    void textWrittenAfterTheFindingPastABlankLineStays() {
        ReviewFile file = parse(source(PR_201)
                .replace(
                        "- **Rule:** Concurrency & Performance - monotonic clocks for intervals\n",
                        "- **Rule:** Concurrency & Performance - monotonic clocks for intervals\n\n"
                                + "A note the reviewer wrote under the warnings.\n"));

        ReviewFile edited = ReviewFileEditor.removeFinding(file, id("201-W2")).orElseThrow();

        assertThat(text(edited)).contains("A note the reviewer wrote under the warnings.\n");
        assertThat(text(edited)).doesNotContain("##### 201-W2");
    }

    @Test
    void aHeadingWithItsOwnTextStays() {
        ReviewFile file = parse(source(PR_201).replace("#### Nitpicks\n\n", "#### Nitpicks\n\nOptional polish.\n\n"));

        ReviewFile edited = ReviewFileEditor.removeFinding(file, id("201-N1")).orElseThrow();

        assertThat(text(edited)).contains("#### Nitpicks\n\nOptional polish.\n\n## Design notes");
    }

    @Test
    void aHeadingWithOtherFindingsLeftStays() {
        ReviewFile edited =
                ReviewFileEditor.removeFinding(load(PR_201), id("201-W2")).orElseThrow();

        assertThat(text(edited)).contains("#### Warnings (should fix)\n\n##### 201-W1");
        assertThat(text(edited))
                .contains("- **Rule:** Concurrency & Performance - per-tenant limits\n\n#### Suggestions");
    }

    @Test
    void compactLayoutKeepsItsSpacing() {
        ReviewFile file = load(PR_203);

        ReviewFile edited = ReviewFileEditor.removeFinding(file, id("203-W1")).orElseThrow();

        assertThat(text(edited)).contains("## Findings\n## Not verified\n");
        assertStable(edited);
    }

    @Test
    void anUnknownIdIsRefused() {
        EditResult<ReviewFile> result = ReviewFileEditor.removeFinding(load(PR_201), id("201-W9"));

        assertThat(result.reasons()).containsExactly("no finding 201-W9 in the Findings section");
    }

    @Test
    void aDuplicatedIdIsRefused() {
        String source = source(PR_201);
        String w1 = source.substring(source.indexOf("##### 201-W1"), source.indexOf("##### 201-W2"));
        ReviewFile file = parse(source.replace("#### Suggestions\n", w1 + "#### Suggestions\n"));

        EditResult<ReviewFile> result = ReviewFileEditor.removeFinding(file, id("201-W1"));

        assertThat(result.reasons()).containsExactly("R011: finding 201-W1 appears 2 times");
    }
}
