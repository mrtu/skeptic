package dev.joao.skeptic.reviewfile.parse;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileWriter;
import dev.joao.skeptic.reviewfile.SectionBlock;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Wave UXa review, UX5-7: any line {@code # ...} ended a block, also inside a fenced code block, so a finding whose
 * What quotes a shell comment lost the rest of its text, and a Summary with a sub-heading kept only its first part.
 * Lines in a fence are text, and a Summary or Verdict keeps its own sub-headings.
 */
class FencedHeadingsTest {

    static final String FILE = String.join(
            "\n",
            "# PR #101 Review - Fences",
            "",
            "| Review metadata | |",
            "|---|---|",
            "| PR | [#101](https://github.com/example/repo/pull/101) |",
            "| Verdict | Comment |",
            "",
            "## Summary",
            "",
            "The change is fine.",
            "",
            "### Risk",
            "",
            "Low, behind a flag.",
            "",
            "## Findings",
            "",
            "### Warnings",
            "",
            "##### 101-W1 - The build script runs before the check",
            "",
            "- **Where:** `build.sh:3`",
            "- **What:** The script does",
            "",
            "```sh",
            "# build first",
            "make all",
            "~~~",
            "## not a heading either",
            "```",
            "",
            "- **Failure:** The check sees stale output.",
            "",
            "##### 101-W2 - Another",
            "",
            "- **What:** Text with",
            "  ~~~",
            "  ### quoted",
            "  ~~~",
            "- **Failure:** None.",
            "",
            "## Verdict",
            "",
            "**Comment.**",
            "",
            "#### Why",
            "",
            "Questions only.",
            "");

    static ReviewFile parse() {
        return ReviewFileParser.create()
                .parse(FILE.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow();
    }

    static FindingBlock finding(ReviewFile file, String id) {
        return file.blocks().stream()
                .filter(b -> b instanceof FindingBlock f && f.id().toString().equals(id))
                .map(b -> (FindingBlock) b)
                .findFirst()
                .orElseThrow();
    }

    static SectionBlock section(ReviewFile file, String heading) {
        return file.blocks().stream()
                .filter(b -> b instanceof SectionBlock s && s.heading().strip().equals(heading))
                .map(b -> (SectionBlock) b)
                .findFirst()
                .orElseThrow();
    }

    @Test
    void aHeadingLikeLineInAFenceStaysInItsFinding() {
        ReviewFile file = parse();

        FindingBlock w1 = finding(file, "101-W1");
        assertThat(w1.rawText()).contains("# build first", "make all", "## not a heading either", "**Failure:**");
        assertThat(w1.fields()).containsKey("Failure");
        assertThat(finding(file, "101-W2").rawText()).contains("### quoted", "**Failure:** None.");
        List<String> headings = file.blocks().stream()
                .filter(b -> b instanceof SectionBlock)
                .map(b -> ((SectionBlock) b).heading().strip())
                .toList();
        assertThat(headings).doesNotContain("# build first", "## not a heading either", "### quoted");
    }

    @Test
    void theSummaryAndTheVerdictKeepTheirSubHeadingsAndOtherSectionsDoNot() {
        ReviewFile file = parse();

        assertThat(section(file, "## Summary").body()).contains("### Risk", "Low, behind a flag.");
        assertThat(section(file, "## Verdict").body()).contains("#### Why", "Questions only.");
        assertThat(section(file, "## Findings").body())
                .as("the findings' own sections still end it")
                .doesNotContain("### Warnings");
        assertThat(file.buildView().findings()).hasSize(2);
    }

    @Test
    void theFileStillWritesBackByteForByte() {
        ReviewFile file = parse();
        List<Block> blocks = file.blocks();

        assertThat(new String(ReviewFileWriter.create().write(file), StandardCharsets.UTF_8))
                .isEqualTo(FILE);
        assertThat(blocks).isNotEmpty();
    }
}
