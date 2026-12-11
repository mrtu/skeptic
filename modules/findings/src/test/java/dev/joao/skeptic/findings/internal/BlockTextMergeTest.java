package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * What a merge stores of a finding's text (THR review T2-2): the block as the review file has it, hashed, so a
 * re-review that rewrites only a code block or a continuation line changes the hash a proposal's basis compares, and
 * the fields a reopen as a new finding writes keep their Markdown where they are one line.
 */
class BlockTextMergeTest {
    private static final String FILE = """
            # PR #401 Review - Keys

            | Review metadata | |
            |---|---|
            | PR | #401 |

            ## Findings

            #### Warnings (should fix)

            ##### 401-W1 - Key is a `String`
            - **Where:** `src/A.java:5`
            - **Raised:** 2026-03-01 · **Status:** Open
            - **What:** The key joins tenant and name,
              so two tenants can collide.
            - **Failure:** A tenant named `a:b` collides:
            ```java
            key = tenant + ":" + name;
            ```
            - **Rule:** Correctness - [structured keys](https://example.com/k)

            ## Review log
            """;

    private static Finding w1(String text) {
        return ReviewFileParser.create()
                .parse(text.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow()
                .buildView()
                .findings()
                .getFirst();
    }

    @Test
    void theHashIsTheBlocksSoAChangedCodeBlockOrContinuationLineChangesIt() {
        Finding before = w1(FILE);
        Finding code = w1(FILE.replace("key = tenant + \":\" + name;", "key = tenant + name;"));
        Finding continued = w1(FILE.replace("so two tenants can collide.", "so two tenants share a key."));

        assertThat(FileText.hash(before))
                .isEqualTo(AnchorRows.sha256(before.block().orElseThrow()));
        assertThat(FileText.hash(code)).isNotEqualTo(FileText.hash(before));
        assertThat(FileText.hash(continued)).isNotEqualTo(FileText.hash(before));
        assertThat(FileText.block(FileText.encode(before))).isEqualTo(before.block());
    }

    @Test
    void aFindingWithNoBlockIsHashedByItsFields() {
        Finding before = w1(FILE);
        Finding noBlock = new Finding(
                before.id(),
                before.severity(),
                before.title(),
                before.where(),
                before.raised(),
                before.status(),
                before.what(),
                before.failure(),
                before.rule());

        assertThat(FileText.hash(noBlock)).isEqualTo(AnchorRows.sha256(FileText.encode(noBlock)));
        assertThat(FileText.block(FileText.encode(noBlock))).isEmpty();
    }

    @Test
    void theStoredFieldsKeepTheirMarkdownWhenTheyAreOneLine() {
        FindingText text = FileText.formattedText(FileText.encode(w1(FILE))).orElseThrow();

        assertThat(text.title()).isEqualTo("Key is a `String`");
        assertThat(text.where()).isEqualTo("`src/A.java:5`");
        assertThat(text.rule()).isEqualTo("Correctness - [structured keys](https://example.com/k)");
        // Over several lines, the words the view read
        assertThat(text.what()).isEqualTo(w1(FILE).what().orElseThrow());
        assertThat(text.failure()).isEqualTo(w1(FILE).failure());
        assertThat(FileText.formattedText(null)).isEqualTo(Optional.empty());
        // The view's words where they are read as data, for the ask's context and the proposal's text
        assertThat(FileText.text(FileText.encode(w1(FILE))).orElseThrow().where())
                .isEqualTo(w1(FILE).where().orElseThrow());
    }
}
