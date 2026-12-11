package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A reopen writes the finding back as the review file had it, under the section of its id's letter (THR review T2-1,
 * T2-2): the reviewer's {@code ScratchReopenSectionTest}, made a regression test.
 */
class ReopenBlockExportTest {
    @TempDir
    Path dir;

    private ExportFixture f;
    private ProposalFixture p;
    private final DocumentedRulesLint rules = new DocumentedRulesLint();

    @BeforeEach
    void setUp() {
        f = new ExportFixture(dir);
        p = new ProposalFixture(f, ReopenProbe.accepting());
    }

    @AfterEach
    void close() {
        f.close();
    }

    private ExportResult export() {
        return p.exporter(rules, ReopenProbe.accepting()).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));
    }

    private void reopenS1() {
        FindingKey s1 = f.key("301-S1");
        PendingEdit reopen = p.propose(s1, EditPayload.Accept.reopen(ExportFixture.text("x"), "Still collides"));
        recorded(p.edits.accept(reopen.id(), "joao", false));
    }

    /** The lines from {@code 301-S1}'s heading to the blank line after it, and the section heading above it. */
    private static String[] block(String text) {
        String section = "";
        int at = text.indexOf("##### 301-S1");
        for (String line : text.substring(0, at).split("\n")) {
            if (line.startsWith("#### ")) {
                section = line;
            }
        }
        int end = text.indexOf("\n\n", at);
        return new String[] {section, text.substring(at, end + 1)};
    }

    @Test
    void aSuggestionMadeAWarningIsReopenedUnderSuggestionsAndTheLintHasR014() {
        FindingKey s1 = f.key("301-S1");
        recorded(p.edits.changeSeverity(s1, Severity.WARNING, "joao"));
        assertThat(export()).isInstanceOf(ExportResult.Exported.class);
        assertThat(f.column(s1, "current_severity")).contains("WARNING");
        p.voidS1();
        reopenS1();

        ExportResult result = export();

        assertThat(result).as(result.toString()).isInstanceOf(ExportResult.Exported.class);
        String text = f.fileText();
        assertThat(block(text)[0]).startsWith("#### Suggestions");
        assertThat(DocumentedRulesLint.check(text, PR)).isEmpty();
        // The same file with the finding under Warnings is what the real linter refuses (manifest FAIL_wrong_section)
        String moved = text.replace("#### Suggestions\n\n##### 301-S1", "#### Warnings (should fix)\n\n##### 301-S1");
        assertThat(DocumentedRulesLint.check(moved, PR))
                .extracting(v -> v.ruleId())
                .contains("R014");
    }

    @Test
    void aReopenWritesTheBlockTheFileHadWithItsBackticksAndContinuationLines() {
        // A block with Markdown and a continuation line, merged as a re-review wrote it
        String fixture = f.fixtureText()
                .replace(
                        "- **What:** The key concatenates tenant and name.",
                        "- **What:** The key concatenates `tenant` and [name](https://example.com/n),\n"
                                + "  so two tenants can share one key.");
        p.write(fixture);
        p.merge(fixture);
        String before = block(fixture)[1];
        p.voidS1();
        assertThat(f.fileText()).doesNotContain("##### 301-S1");
        reopenS1();

        ExportResult result = export();

        assertThat(result).as(result.toString()).isInstanceOf(ExportResult.Exported.class);
        String[] after = block(f.fileText());
        assertThat(after[1]).isEqualTo(before);
        assertThat(after[1])
                .contains("- **Where:** `src/main/java/io/example/settings/SettingsCache.java:30`")
                .contains("  so two tenants can share one key.");
        assertThat(DocumentedRulesLint.check(f.fileText(), PR)).isEmpty();
    }
}
