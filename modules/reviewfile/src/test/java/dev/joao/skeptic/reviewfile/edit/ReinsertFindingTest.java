package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.assertStable;
import static dev.joao.skeptic.reviewfile.edit.EditFixtures.id;
import static dev.joao.skeptic.reviewfile.edit.EditFixtures.parse;
import static dev.joao.skeptic.reviewfile.edit.EditFixtures.text;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * {@link ReviewFileEditor#reinsertFinding} writes a closed finding back from its block, kept as it is, under the section
 * of its id's letter (FIX-34, THR review T2-1, T2-2), and {@link Finding#block} is that block as the file has it.
 */
class ReinsertFindingTest {
    /** 401-S1 as the review file had it: backticks, a link, a continuation line and a fenced block. */
    private static final String S1 = """
            ##### 401-S1 - Key is a `String`
            - **Where:** `src/A.java:5`
            - **Raised:** 2026-03-01 · **Status:** Open
            - **What:** The key joins [tenant](https://example.com/t) and name,
              so two tenants can collide.
            - **Failure:** A tenant named `a:b` collides:
            ```java
            key = tenant + ":" + name;
            ```
            - **Rule:** Correctness - structured keys
            - **Severity:** Warning (changed from Suggestion on 2026-03-02)
            """;

    private static final String FILE = """
            # PR #401 Review - Keys

            | Review metadata | |
            |---|---|
            | PR | #401 |

            ## Findings

            #### Warnings (should fix)

            ##### 401-W1 - Cache is stale
            - **Where:** `src/B.java:1`
            - **Raised:** 2026-03-01 · **Status:** Open
            - **What:** w
            - **Failure:** f
            - **Rule:** r

            ## Review log

            ### 2026-03-02 - re-review @ `1111111111` (skill 2026-09-09) - Request Changes

            Second pass.

            | ID | Disposition | Rationale |
            |---|---|---|
            | 401-W1 | Open | Unchanged |
            | 401-S1 | Fixed | Gone |

            ## Not verified

            - Nothing.
            """;

    @Test
    void aBlockGoesBackAsItIsUnderTheSectionOfItsLetterWithStatusOpen() {
        ReviewFile file = parse(FILE);

        EditResult<ReviewFile> result =
                ReviewFileEditor.reinsertFinding(file, id("401-S1"), S1.replace("Status:** Open", "Status:** Fixed"));

        assertThat(result).isInstanceOf(EditResult.Applied.class);
        ReviewFile done = ((EditResult.Applied<ReviewFile>) result).value();
        String text = text(done);
        // Its severity is a Warning, but an id keeps its letter's section for life (R014)
        assertThat(text)
                .contains("#### Warnings (should fix)\n\n##### 401-W1")
                .contains("- **Rule:** r\n\n#### Suggestions\n\n" + S1 + "\n## Review log");
        assertStable(done);
    }

    @Test
    void aSecondFindingOfTheLetterGoesAtTheEndOfItsSection() {
        ReviewFile file = parse(FILE.replace("##### 401-W1", "##### 401-W2").replace("| 401-W1 |", "| 401-W2 |"));
        ReviewFile withW1 = ((EditResult.Applied<ReviewFile>) ReviewFileEditor.reinsertFinding(
                        file,
                        id("401-W1"),
                        "##### 401-W1 - Back\n- **Where:** `x.java:1`\n- **Raised:** 2026-03-01"
                                + " · **Status:** Fixed\n- **What:** w\n- **Failure:** f\n- **Rule:** r\n"))
                .value();

        assertThat(text(withW1))
                .contains("- **Rule:** r\n\n##### 401-W1 - Back\n")
                .doesNotContain("Suggestions");
        assertThat(ReviewFileEditor.findingIds(withW1)).containsExactly(id("401-W2"), id("401-W1"));
    }

    @Test
    void aBlockOfAnotherIdOrOfMoreThanOneBlockOrOfAnIdInTheFileIsRefused() {
        ReviewFile file = parse(FILE);

        assertThat(ReviewFileEditor.reinsertFinding(file, id("401-S2"), S1).reasons())
                .containsExactly("the text of 401-S2 is the block of 401-S1");
        assertThat(ReviewFileEditor.reinsertFinding(file, id("401-S1"), S1 + "## Review log\nInjected.\n")
                        .reasons())
                .containsExactly("the text of 401-S1 does not read as one finding block");
        assertThat(ReviewFileEditor.reinsertFinding(file, id("401-W1"), S1.replace("401-S1", "401-W1"))
                        .reasons())
                .containsExactly("R011: finding 401-W1 is already in the Findings section");
    }

    @Test
    void theViewHoldsEachFindingsBlockWithoutTheBlankLinesAndTextAfterIt() {
        String withTail = FILE.replace("- **Rule:** r\n", "- **Rule:** r\n\nA note written after the finding.\n");

        Finding w1 = parse(withTail).buildView().findings().getFirst();

        assertThat(w1.block())
                .contains("##### 401-W1 - Cache is stale\n- **Where:** `src/B.java:1`\n- **Raised:** 2026-03-01 ·"
                        + " **Status:** Open\n- **What:** w\n- **Failure:** f\n- **Rule:** r\n");
        assertThat(((FindingBlock) parse(withTail).blocks().stream()
                                .filter(FindingBlock.class::isInstance)
                                .findFirst()
                                .orElseThrow())
                        .rawText())
                .endsWith("A note written after the finding.\n\n");
    }

    @Test
    void findingBlockWritesTheFieldsOfAFindingWithNoBlockAndRefusesALineBreak() {
        NewFinding finding = new NewFinding(
                Severity.WARNING,
                "Key is a string",
                "`src/A.java:5`",
                LocalDate.of(2026, 3, 1),
                "w",
                Optional.of("f"),
                "r");

        assertThat(ReviewFileEditor.findingBlock(id("401-S1"), finding))
                .isEqualTo(EditResult.applied("##### 401-S1 - Key is a string\n- **Where:** `src/A.java:5`\n"
                        + "- **Raised:** 2026-03-01 · **Status:** Open\n- **What:** w\n- **Failure:** f\n"
                        + "- **Rule:** r\n"));
        assertThat(ReviewFileEditor.findingBlock(
                                id("401-S1"),
                                new NewFinding(
                                        Severity.WARNING,
                                        "X\n- **Where:** Evil.java:1",
                                        "`src/A.java:5`",
                                        LocalDate.of(2026, 3, 1),
                                        "w",
                                        Optional.of("f"),
                                        "r"))
                        .reasons())
                .isNotEmpty();
    }
}
