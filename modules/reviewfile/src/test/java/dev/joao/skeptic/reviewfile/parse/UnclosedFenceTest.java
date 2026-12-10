package dev.joao.skeptic.reviewfile.parse;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.LogEntryBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileWriter;
import dev.joao.skeptic.reviewfile.SectionBlock;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Wave UXb review, F25-1: a fence left open swallowed every later finding, the Review log and the Verdict, while the
 * linter, which matches headings on every line, still passed the file. A fence is honoured only when it closes before
 * the next finding heading or a level 2 heading the linter reads as a section.
 */
class UnclosedFenceTest {

    /** {@link FencedHeadingsTest#FILE} less the fence that closes the block in 101-W1. */
    static final String UNCLOSED = FencedHeadingsTest.FILE.replaceFirst("## not a heading either\n```\n", "\n");

    static ReviewFile parse(String text) {
        return ReviewFileParser.create()
                .parse(text.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow();
    }

    static List<String> sections(ReviewFile file) {
        return file.blocks().stream()
                .filter(b -> b instanceof SectionBlock)
                .map(b -> ((SectionBlock) b).heading().strip())
                .toList();
    }

    @Test
    void theFixtureLessOneClosingFenceKeepsBothFindingsAndTheVerdict() {
        assertThat(UNCLOSED).isNotEqualTo(FencedHeadingsTest.FILE);
        ReviewFile file = parse(UNCLOSED);

        assertThat(file.buildView().findings()).hasSize(2);
        FindingBlock w1 = FencedHeadingsTest.finding(file, "101-W1");
        assertThat(w1.rawText()).doesNotContain("101-W2", "## Verdict");
        assertThat(FencedHeadingsTest.finding(file, "101-W2").fields()).containsKey("Failure");
        assertThat(sections(file)).contains("## Verdict");
        assertThat(new String(ReviewFileWriter.create().write(file), StandardCharsets.UTF_8))
                .isEqualTo(UNCLOSED);
    }

    @Test
    void aFenceLeftOpenInTheLastFindingDoesNotSwallowTheLogOrTheVerdict() {
        String text = String.join(
                "\n",
                "# PR #101 Review - Open fence",
                "",
                "| Review metadata | |",
                "|---|---|",
                "| PR | [#101](https://github.com/example/repo/pull/101) |",
                "| Verdict | Comment |",
                "",
                "## Findings",
                "",
                "### Warnings",
                "",
                "##### 101-W1 - Quotes an open fence",
                "",
                "- **What:** The README starts",
                "  ```md",
                "- **Failure:** Readers see code.",
                "",
                "## Review log",
                "",
                "### 2026-12-01 - Review @ `abcdef1` (skill 2026-11-30) - Comment",
                "",
                "First pass.",
                "",
                "## Verdict",
                "",
                "**Comment.**",
                "");
        ReviewFile file = parse(text);

        assertThat(FencedHeadingsTest.finding(file, "101-W1").fields()).containsKey("Failure");
        assertThat(FencedHeadingsTest.finding(file, "101-W1").rawText()).doesNotContain("## Review log");
        assertThat(file.blocks()).anyMatch(b -> b instanceof LogEntryBlock);
        assertThat(sections(file)).contains("## Review log", "## Verdict");
        assertThat(new String(ReviewFileWriter.create().write(file), StandardCharsets.UTF_8))
                .isEqualTo(text);
    }

    @Test
    void aFindingHeadingBeforeTheCloserIsAFindingAsTheLinterReadsIt() {
        String text = String.join(
                "\n",
                "# PR #101 Review - Fence around a finding",
                "",
                "| Review metadata | |",
                "|---|---|",
                "| PR | [#101](https://github.com/example/repo/pull/101) |",
                "| Verdict | Comment |",
                "",
                "## Findings",
                "",
                "##### 101-W1 - Opens a fence",
                "",
                "```",
                "##### 101-W2 - Inside the fence",
                "```",
                "",
                "## Verdict",
                "",
                "**Comment.**",
                "");
        ReviewFile file = parse(text);

        assertThat(file.buildView().findings()).hasSize(2);
        assertThat(new String(ReviewFileWriter.create().write(file), StandardCharsets.UTF_8))
                .isEqualTo(text);
    }

    @Test
    void aClosedFenceStillHoldsHeadingsThatAreNotSections() {
        ReviewFile file = parse(FencedHeadingsTest.FILE);

        assertThat(FencedHeadingsTest.finding(file, "101-W1").rawText())
                .contains("# build first", "## not a heading either", "**Failure:**");
        assertThat(file.buildView().findings()).hasSize(2);
    }
}
