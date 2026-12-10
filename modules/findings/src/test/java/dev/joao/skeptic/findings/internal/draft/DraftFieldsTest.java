package dev.joao.skeptic.findings.internal.draft;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A finding's fields as the file has them, whatever characters the agent put there. */
class DraftFieldsTest {
    private static FindingBlock block(String what) {
        String text = "# PR #1 Review\n\n## Findings\n\n#### Warnings (should fix)\n\n##### 1-W2 - Finding W2\n"
                + "- **Where:** `a/B.java:5`\n- **Raised:** 2026-12-01 · **Status:** Open\n"
                + "- **What:** " + what + "\n- **Failure:** It breaks.\n- **Rule:** Rule\n\n## Verdict\n\nx\n";
        return ReviewFileParser.create()
                .parse(text.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow()
                .blocks()
                .stream()
                .filter(FindingBlock.class::isInstance)
                .map(FindingBlock.class::cast)
                .findFirst()
                .orElseThrow();
    }

    @Test
    void aUnicodeLineSeparatorInAFieldIsPartOfIt() {
        String what = "<b>x</b> \"q\"      after";

        assertThat(DraftGenerator.raw(Optional.of(block(what)), "What")).contains(what);
        assertThat(DraftGenerator.raw(Optional.of(block(what)), "Failure")).contains("It breaks.");
    }

    @Test
    void onlyAsciiSpacesAndLineEndsAreTrimmed() {
        assertThat(DraftGenerator.trim(" \t\r\n x    \n")).isEqualTo("x   ");
        assertThat(DraftGenerator.trim("  ")).isEmpty();
    }

    @Test
    void aFieldTheBlockDoesNotHaveIsEmpty() {
        assertThat(DraftGenerator.raw(Optional.of(block("w")), "Evidence")).isEmpty();
        assertThat(DraftGenerator.raw(Optional.empty(), "What")).isEmpty();
    }
}
