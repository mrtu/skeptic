package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The merge sets every finding's status from the file (wave M2b review, X-1): in the Findings section means
 * {@code OPEN} or {@code REGRESSED}, else the newest log disposition, for findings that left the file too.
 */
class MergeStatusTest {
    @TempDir
    Path dir;

    private ExportFixture f;

    @AfterEach
    void close() {
        if (f != null) {
            f.close();
        }
    }

    /** The fixture after a re-review that fixed 301-W2 and removed it from Findings. */
    static String w2Fixed(String fixture) {
        return fixture.replaceAll("(?s)##### 301-W2.*?(?=#### Suggestions)", "").replace("## Review log\n\n", """
                        ## Review log

                        ### 2026-03-08 - re-review @ `3333333333` (skill 2026-09-09) - Request Changes

                        The new head bounds the cache. 301-W2 is fixed by it.

                        | ID | Disposition | Rationale |
                        |---|---|---|
                        | 301-W1 | Open | Still no invalidation |
                        | 301-W2 | Fixed | The map is bounded now |
                        | 301-W3 | Fixed | No change |
                        | 301-S1 | Open | Unchanged |

                        """);
    }

    private void merge(String text) {
        var view = ReviewFileParser.create()
                .parse(text.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow()
                .buildView();
        FindingsModule.merger(f.db.dataSource(), f.ids).mergeAndPersist(PR, view, f.job());
    }

    @Test
    void aFindingTheReReviewFixedAndRemovedIsFixedAndTakesNoEdit() {
        f = new ExportFixture(dir);
        FindingKey w2 = f.key("301-W2");

        merge(w2Fixed(f.fixtureText()));

        assertThat(f.column(w2, "status")).contains("FIXED");
        assertThat(f.column(f.key("301-W1"), "status")).contains("OPEN");
        assertThat(f.edits.changeSeverity(w2, Severity.BLOCKER, "joao")).isInstanceOf(EditOutcome.Refused.class);
        assertThat(f.edits.voidFinding(w2, "gone", "joao")).isInstanceOf(EditOutcome.Refused.class);
    }

    @Test
    void aVoidedFindingTheAgentRaisesAgainUnderItsIdIsOpen() {
        f = new ExportFixture(dir);
        FindingKey w1 = f.key("301-W1");
        History.seed(
                f.db.dataSource(),
                seeded -> seeded.sql("UPDATE finding SET status = 'VOIDED' WHERE key = ?")
                        .param(w1.value())
                        .update());

        merge(f.fixtureText());

        assertThat(f.column(w1, "status")).contains("OPEN");
    }

    @Test
    void aFindingTheFileSaysIsRegressedIsRegressed() {
        f = new ExportFixture(dir);

        merge(
                f.fixtureText()
                        .replace(
                                "**Raised:** 2026-03-01 · **Status:** Open\n- **What:** The map grows",
                                "**Raised:** 2026-03-01 · **Status:** Regressed (the bound was removed)\n- **What:** The map grows"));

        assertThat(f.column(f.key("301-W2"), "status")).contains("REGRESSED");
        assertThat(f.column(f.key("301-W1"), "status")).contains("OPEN");
    }

    @Test
    void aDraftNoFileHasStaysADraft() {
        f = new ExportFixture(dir);
        FindingKey draft = f.draft("301-W9", Severity.WARNING, "Draft");

        merge(w2Fixed(f.fixtureText()));

        assertThat(f.column(draft, "status")).contains("DRAFT");
    }
}
