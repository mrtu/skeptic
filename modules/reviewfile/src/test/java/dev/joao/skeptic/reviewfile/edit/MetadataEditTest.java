package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.MetadataBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import org.junit.jupiter.api.Test;

/** Metadata rows: {@code Reviewed at head} and {@code Base SHA} move with the head an export records. */
class MetadataEditTest {

    @Test
    void reviewedAtHeadReplacesOneRow() {
        ReviewFile file = load(PR_201);

        ReviewFile edited = ReviewFileEditor.setReviewedAtHead(file, NEW_HEAD).orElseThrow();

        assertThat(text(edited))
                .isEqualTo(text(file)
                        .replace(
                                "| Reviewed at head | `1111111111111111111111111111111111111111` |",
                                "| Reviewed at head | `" + NEW_HEAD.hex() + "` |"));
        Metadata metadata = edited.buildView().metadata().orElseThrow();
        assertThat(metadata.reviewedAtHead()).isEqualTo(NEW_HEAD.hex());
        assertThat(metadata.baseSha()).contains("2222222222222222222222222222222222222222");
        assertThat(removed(file, edited)).singleElement().isInstanceOf(MetadataBlock.class);
        assertThat(added(file, edited)).singleElement().isInstanceOf(MetadataBlock.class);
        assertStable(edited);
    }

    @Test
    void baseShaReplacesOneRow() {
        ReviewFile file = load(PR_201);

        ReviewFile edited = ReviewFileEditor.setBaseSha(file, NEW_BASE).orElseThrow();

        assertThat(text(edited))
                .isEqualTo(text(file)
                        .replace(
                                "| Base SHA | `2222222222222222222222222222222222222222` |",
                                "| Base SHA | `" + NEW_BASE.hex() + "` |"));
        assertThat(edited.buildView().metadata().orElseThrow().baseSha()).contains(NEW_BASE.hex());
    }

    @Test
    void anyRowCanBeSetAndTheKeyCellIsKept() {
        ReviewFile file =
                parse(source(PR_201).replace("| Verdict | Request Changes |", "| **Verdict** | Request Changes |"));

        ReviewFile edited =
                ReviewFileEditor.setMetadataRow(file, "Verdict", "Approve").orElseThrow();
        edited = ReviewFileEditor.setMetadataRow(edited, "Review performed", "2026-02-10")
                .orElseThrow();

        assertThat(text(edited))
                .contains("| **Verdict** | Approve |\n")
                .contains("| Review performed | 2026-02-10 |\n")
                .doesNotContain("Request Changes |");
        assertThat(edited.buildView().metadata().orElseThrow().verdict()).contains("Approve");
    }

    @Test
    void onlyTheFirstOfTwoRowsWithTheKeyChanges() {
        ReviewFile file = parse(source(PR_201).replace("| CI | 3 success |\n", "| CI | 3 success |\n| CI | old |\n"));

        ReviewFile edited =
                ReviewFileEditor.setMetadataRow(file, "CI", "4 success").orElseThrow();

        assertThat(text(edited)).contains("| CI | 4 success |\n| CI | old |\n");
    }

    @Test
    void badValuesAndMissingRowsAreRefused() {
        ReviewFile file = load(PR_201);

        assertThat(ReviewFileEditor.setMetadataRow(file, "Linear", "OA-1").reasons())
                .containsExactly("the metadata table has no 'Linear' row");
        assertThat(ReviewFileEditor.setMetadataRow(file, "CI", "a | b").reasons())
                .containsExactly("the value of CI contains '|', which would split the table cell");
        assertThat(ReviewFileEditor.setMetadataRow(file, "CI", "a\nb").reasons())
                .containsExactly("the value of CI must be one line without control characters");
        assertThat(ReviewFileEditor.setMetadataRow(file, "CI", " ").reasons())
                .containsExactly("the value of CI is blank");
        ReviewFile noTable = parse("# PR #201 Review - x\n\n## Findings\n");
        assertThat(ReviewFileEditor.setReviewedAtHead(noTable, NEW_HEAD).reasons())
                .containsExactly("the file has no metadata table");
    }
}
