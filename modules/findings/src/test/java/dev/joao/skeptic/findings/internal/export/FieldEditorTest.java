package dev.joao.skeptic.findings.internal.export;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileWriter;
import dev.joao.skeptic.reviewfile.edit.EditResult;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The field replacement the export uses for a text edit (wave M2a review, X-1). */
class FieldEditorTest {
    private static final FindingFileId N1 = FindingFileId.parse("501-N1").orElseThrow();

    private static final String FILE = """
            # PR #501 Review - Fields

            | Review metadata | |
            |---|---|
            | PR | #501 |

            ## Findings

            #### Nitpicks

            ##### 501-N1 - Old title
            - **Where:** `A.java:1`
            - **Raised:** 2026-03-01 · **Status:** Open
            - **What:** First line of what
              continues here
              and here
            - **Rule:** Naming

            ## Verdict

            Approve.
            """;

    private static ReviewFile parse(String text) {
        return ReviewFileParser.create()
                .parse(text.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow();
    }

    private static String text(ReviewFile file) {
        return new String(ReviewFileWriter.create().write(file), StandardCharsets.UTF_8);
    }

    private static ReviewFile applied(EditResult<ReviewFile> result) {
        return result.orElseThrow();
    }

    @Test
    void replacesTheTitleAndAWholeFieldWithItsContinuationLines() {
        ReviewFile edited =
                applied(FieldEditor.replace(parse(FILE), N1, Optional.of("New title"), Map.of("What", "One line")));

        assertThat(text(edited))
                .isEqualTo(FILE.replace("Old title", "New title")
                        .replace("First line of what\n  continues here\n  and here", "One line"));
        FindingBlock block = (FindingBlock) edited.blocks().stream()
                .filter(FindingBlock.class::isInstance)
                .findFirst()
                .orElseThrow();
        assertThat(block.title()).isEqualTo("New title");
        assertThat(block.fields()).containsEntry("What", "One line");
    }

    @Test
    void aFieldTheBlockLacksIsAddedAfterTheLastFieldLine() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Failure", "Readers guess");
        ReviewFile edited = applied(FieldEditor.replace(parse(FILE), N1, Optional.empty(), fields));

        assertThat(text(edited)).contains("- **Rule:** Naming\n- **Failure:** Readers guess\n\n## Verdict");
    }

    @Test
    void aFieldSharingALineKeepsTheRestOfTheLine() {
        ReviewFile edited =
                applied(FieldEditor.replace(parse(FILE), N1, Optional.empty(), Map.of("Raised", "2026-03-02")));

        assertThat(text(edited)).contains("- **Raised:** 2026-03-02 · **Status:** Open\n");
    }

    private static final String FENCED = """
            # PR #501 Review - Fields

            | Review metadata | |
            |---|---|
            | PR | #501 |

            ## Findings

            #### Nitpicks

            ##### 501-N1 - Old title
            - **Where:** `A.java:1`
            - **Raised:** 2026-03-01 · **Status:** Open
            - **What:** The value is read twice
            ```java
            int v = read();

            return v;
            ```
            - **Rule:** Naming

            ## Verdict

            Approve.
            """;

    @Test
    void aTextEditNeverRemovesAFenceOrTheLinesOfAFencedBlock() {
        // Wave M2b review, E-1: the opening fence and its first line went, the rest of the block stayed open
        ReviewFile edited =
                applied(FieldEditor.replace(parse(FENCED), N1, Optional.empty(), Map.of("What", "Read once")));

        assertThat(text(edited)).isEqualTo(FENCED.replace("The value is read twice", "Read once"));
    }

    @Test
    void anUnindentedContinuationBeforeAFenceGoesAndTheFenceStays() {
        String file = FENCED.replace("read twice\n```java", "read twice\nwhen the cache is cold\n```java");

        ReviewFile edited =
                applied(FieldEditor.replace(parse(file), N1, Optional.empty(), Map.of("What", "Read once")));

        assertThat(text(edited)).isEqualTo(FENCED.replace("The value is read twice", "Read once"));
    }

    @Test
    void aFieldMarkerInsideAFencedBlockIsNotAField() {
        String file = FENCED.replace("int v = read();", "- **Failure:** in code");

        ReviewFile edited = applied(FieldEditor.replace(parse(file), N1, Optional.empty(), Map.of("Failure", "Slow")));

        String text = text(edited);
        assertThat(text).contains("```java\n- **Failure:** in code\n");
        assertThat(text).contains("- **Rule:** Naming\n- **Failure:** Slow\n");
    }

    @Test
    void anUnknownFindingIsRefused() {
        EditResult<ReviewFile> result = FieldEditor.replace(
                parse(FILE), FindingFileId.parse("501-W1").orElseThrow(), Optional.of("x"), Map.of());

        assertThat(result.reasons()).containsExactly("no finding 501-W1 in the Findings section");
    }

    @Test
    void aMiddleDotInAValueIsNotAFieldSeparatorUnlessAFieldMarkerFollowsIt() {
        // F13-8: the agent wrote a middle dot inside What, and the user replaced the whole value
        String withDot = FILE.replace(
                "- **What:** First line of what\n  continues here\n  and here",
                "- **What:** Entries stay · even after a config push.");

        ReviewFile edited = applied(FieldEditor.replace(
                parse(withDot), N1, Optional.empty(), Map.of("What", "Entries are never evicted.")));

        assertThat(text(edited))
                .contains("- **What:** Entries are never evicted.\n- **Rule:** Naming")
                .doesNotContain("even after a config push");
    }

    @Test
    void aMiddleDotFollowedByAFieldMarkerStillEndsTheField() {
        String sharing = FILE.replace(
                "- **Raised:** 2026-03-01 · **Status:** Open", "- **Raised:** 2026 · 03 · **Status:** Open");

        ReviewFile edited =
                applied(FieldEditor.replace(parse(sharing), N1, Optional.empty(), Map.of("Raised", "2026-03-02")));

        assertThat(text(edited)).contains("- **Raised:** 2026-03-02 · **Status:** Open\n");
    }
}
