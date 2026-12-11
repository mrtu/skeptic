package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static dev.joao.skeptic.findings.export.ProposalFixture.title;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.internal.AnchorRows;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The export and proposals (THR-2): a proposal is never written until accepted, a proposal of a finding the file
 * closed lapses, and the two new kinds, {@code ANCHOR} and {@code REOPEN}, export and lint.
 */
class ProposalExportTest {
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

    private ExportResult export(ReopenProbe reopen) {
        return p.exporter(rules, reopen).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));
    }

    private List<Anchor> anchors(FindingKey key) {
        return AnchorRows.read(f.jdbc(), key).stream()
                .map(AnchorRows.Stored::anchor)
                .toList();
    }

    @Test
    void aProposalIsNeverExportedAndThePendingEditsTheDraftsAndThePlanReadExcludeIt() {
        p.propose(f.key("301-W1"), new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        p.propose(f.key("301-W2"), title("Unbounded"));

        // PendingEdits.pending is what the export, the review drafts' digest (UX5-4) and a review's plan() read
        assertThat(p.edits.pending(PR)).isEmpty();
        assertThat(export(ReopenProbe.accepting())).isEqualTo(new ExportResult.NothingPending(0));
        assertThat(f.fileText()).isEqualTo(f.fixtureText());
        assertThat(rules.seen).isEmpty();
    }

    @Test
    void anAcceptedProposalIsExportedWithTheOtherEdits() {
        PendingEdit proposed =
                p.propose(f.key("301-W1"), new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        recorded(p.edits.accept(proposed.id(), "joao", false));

        ExportResult result = export(ReopenProbe.accepting());

        assertThat(result).isEqualTo(new ExportResult.Exported(List.of(proposed.id()), java.util.Map.of()));
        assertThat(f.fileText()).contains("| 301-W1 | Open | Severity changed from Warning to Nitpick");
    }

    @Test
    void aProposalOfAFindingTheFileClosedSinceLapsesAtTheExport() {
        PendingEdit proposed = p.propose(f.key("301-W2"), title("Unbounded"));
        PendingEdit edit = recorded(p.edits.changeSeverity(f.key("301-W1"), Severity.BLOCKER, "joao"));
        p.write(MergeStatusTest.w2Fixed(f.fixtureText()));

        ExportResult result = export(ReopenProbe.accepting());

        assertThat(result).isInstanceOf(ExportResult.Exported.class);
        assertThat(((ExportResult.Exported) result).edits()).containsExactly(edit.id());
        assertThat(p.state(proposed)).isEqualTo("REPLACED");
        assertThat(p.column(proposed, "closed_reason"))
                .contains("301-W2 is no longer in the Findings section")
                .endsWith("so this proposal lapsed");
    }

    @Test
    void anAnchorEditWritesItsWhereAndStoresItsAnchorAsStated() {
        FindingKey w1 = f.key("301-W1");
        Anchor moved = p.anchor(5, 6, AnchorRole.PRIMARY);
        String where = "`src/main/java/io/example/settings/SettingsCache.java:5-6`";
        PendingEdit proposed = p.propose(w1, EditPayload.Text.reanchor(where, moved));
        recorded(p.edits.accept(proposed.id(), "joao", false));

        ExportResult result = export(ReopenProbe.accepting());

        assertThat(result).as(result.toString()).isInstanceOf(ExportResult.Exported.class);
        assertThat(f.fileText()).contains("- **Where:** " + where, "| 301-W1 | Open | Moved by the reviewer |");
        assertThat(f.fileText()).contains("1 finding moved");
        assertThat(anchors(w1)).first().isEqualTo(moved);
        assertThat(anchors(w1)).filteredOn(a -> a.role() == AnchorRole.PRIMARY).hasSize(1);
        assertThat(f.column(w1, "merged_where")).contains(where.replace("`", ""));
    }

    @Test
    void evidenceIsWrittenAsTextAndStoredAsRelatedAnchors() {
        FindingKey w1 = f.key("301-W1");
        Anchor related = p.anchor(3, 4, AnchorRole.RELATED);
        PendingEdit proposed = p.propose(
                w1,
                new EditPayload.Text(
                        Optional.empty(),
                        Optional.empty(),
                        Optional.of("Also read by the loader."),
                        Optional.empty(),
                        Optional.empty(),
                        List.of(related)));
        recorded(p.edits.accept(proposed.id(), "joao", false));

        assertThat(export(ReopenProbe.accepting())).isInstanceOf(ExportResult.Exported.class);

        assertThat(f.fileText()).contains("- **What:** Also read by the loader.");
        assertThat(anchors(w1)).contains(related);
    }

    @Test
    void aReopenWritesTheStoredFindingBackUnderItsIdWithAnOpenRow() {
        p.voidS1();
        FindingKey s1 = f.key("301-S1");
        PendingEdit reopen =
                p.propose(s1, EditPayload.Accept.reopen(ExportFixture.text("x"), "The key still collides"));
        recorded(p.edits.accept(reopen.id(), "joao", false));
        recorded(p.edits.editText(s1, ProposalFixture.what("String keys collide across tenants."), "joao"));
        // Its severity changes once it is back: the export writes it in the section of the one it had
        assertThat(ProposalFixture.refused(p.edits.changeSeverity(s1, Severity.WARNING, "joao")))
                .containsExactly("the finding is voided: change its severity once its reopen is exported");

        ExportResult result = export(ReopenProbe.accepting());

        assertThat(result).as(result.toString()).isInstanceOf(ExportResult.Exported.class);
        String text = f.fileText();
        assertThat(text)
                .contains(
                        "##### 301-S1 - Settings key is a string",
                        "- **Raised:** 2026-03-01 · **Status:** Open",
                        "- **What:** String keys collide across tenants.",
                        "- **Rule:** Correctness - structured keys",
                        "| 301-S1 | Open | Reopened by the reviewer: The key still collides |",
                        "1 finding reopened")
                .doesNotContain("301-S2");
        assertThat(DocumentedRulesLint.check(text, PR)).isEmpty();
        assertThat(f.column(s1, "status")).contains("OPEN");
        assertThat(p.edits.pending(s1)).isEmpty();
    }

    @Test
    void aReopenTheLinterRefusesIsNotExported() {
        p.voidS1();
        FindingKey s1 = f.key("301-S1");
        PendingEdit reopen =
                p.propose(s1, EditPayload.Accept.reopen(ExportFixture.text("x"), "The key still collides"));
        recorded(p.edits.accept(reopen.id(), "joao", false));
        String before = f.fileText();

        ExportResult result = export(ReopenProbe.refusing());

        assertThat(result)
                .isInstanceOfSatisfying(
                        ExportResult.Refused.class,
                        r -> assertThat(r.reasons()).singleElement().asString().startsWith("REOPEN_NEEDS_NEW_ID: "));
        assertThat(f.fileText()).isEqualTo(before);
        assertThat(p.state(reopen)).isEqualTo("PENDING");
    }

    @Test
    void aPendingReopenOfAFindingTheFileOpenedAgainLapses() {
        p.voidS1();
        FindingKey s1 = f.key("301-S1");
        PendingEdit reopen =
                p.propose(s1, EditPayload.Accept.reopen(ExportFixture.text("x"), "The key still collides"));
        recorded(p.edits.accept(reopen.id(), "joao", false));
        p.write(f.fixtureText());

        ExportResult result = export(ReopenProbe.accepting());

        assertThat(result)
                .isInstanceOfSatisfying(
                        ExportResult.NothingPending.class,
                        n -> assertThat(n.lapsed())
                                .singleElement()
                                .satisfies(l -> assertThat(l.reason()).contains("301-S1 is open again")));
        assertThat(p.state(reopen)).isEqualTo("REPLACED");
    }
}
