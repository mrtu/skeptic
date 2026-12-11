package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static dev.joao.skeptic.findings.export.ProposalFixture.title;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.EditState;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.edits.Proposal;
import dev.joao.skeptic.findings.internal.AnchorRows;
import dev.joao.skeptic.findings.testing.History;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a proposal's basis holds beyond status, severity, block hash and pending edits (T2-5): the primary anchor, for
 * text and anchor proposals, and a draft's title. And the accept's confirmation bound to the differences the user was
 * shown (C-1).
 */
class ProposalBasisTest {
    @TempDir
    Path dir;

    private ExportFixture f;
    private ProposalFixture p;

    @BeforeEach
    void setUp() {
        f = new ExportFixture(dir);
        p = new ProposalFixture(f, ReopenProbe.accepting());
    }

    @AfterEach
    void close() {
        f.close();
    }

    /** Moves the finding's primary anchor to other lines of the cache file, as a merge or a carry would. */
    private void moveAnchor(FindingKey finding, int line) {
        History.seed(
                f.db.dataSource(),
                rows -> AnchorRows.replaceAnchors(
                        rows,
                        finding,
                        List.of(new AnchorRows.Stored(p.anchor(line, line, AnchorRole.PRIMARY), Optional.empty()))));
    }

    private Proposal only(FindingKey finding) {
        assertThat(p.edits.proposals(finding)).hasSize(1);
        return p.edits.proposals(finding).getFirst();
    }

    @Test
    void anAnchorProposalGoesStaleWhenThePrimaryAnchorMoves() {
        FindingKey w1 = f.key("301-W1");
        p.anchor(w1);
        PendingEdit proposed = p.propose(
                w1, EditPayload.Text.reanchor("`SettingsCache.java:31`", p.anchor(31, 31, AnchorRole.PRIMARY)));
        assertThat(only(w1).stale()).isFalse();

        moveAnchor(w1, 32);

        assertThat(only(w1).changedSince()).containsExactly("its primary anchor moved");
        EditOutcome.Refused refusal = (EditOutcome.Refused) p.edits.accept(proposed.id(), "joao", false);
        assertThat(refusal.code()).contains(EditOutcome.PROPOSAL_STALE);
    }

    @Test
    void anEvidenceProposalGoesStaleWhenThePrimaryAnchorMovesButASeverityOneDoesNot() {
        FindingKey w1 = f.key("301-W1");
        p.anchor(w1);
        p.propose(
                w1,
                new EditPayload.Text(
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        List.of(p.anchor(40, 40, AnchorRole.RELATED))));
        p.propose(w1, new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));

        moveAnchor(w1, 32);

        List<Proposal> proposals = p.edits.proposals(w1);
        assertThat(proposals).hasSize(2);
        assertThat(proposals.get(0).changedSince()).containsExactly("its primary anchor moved");
        assertThat(proposals.get(1).changedSince()).isEmpty();
    }

    @Test
    void anAnchorMovedBackIsNoLongerAChange() {
        FindingKey w1 = f.key("301-W1");
        p.anchor(w1);
        p.propose(w1, title("Entries never expire"));

        moveAnchor(w1, 32);
        assertThat(only(w1).stale()).isTrue();
        moveAnchor(w1, 30);

        assertThat(only(w1).stale()).isFalse();
    }

    @Test
    void aDraftsProposalGoesStaleWhenAResubmissionRewritesItsTitle() {
        FindingKey draft = f.draft("301-W8", Severity.WARNING, "Entries never expire");
        p.propose(draft, new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        assertThat(only(draft).stale()).isFalse();

        History.seed(
                f.db.dataSource(),
                rows -> rows.sql("UPDATE finding SET title = ? WHERE key = ?")
                        .param("Entries are read twice")
                        .param(draft.value())
                        .update());

        assertThat(only(draft).changedSince()).containsExactly("its title changed");
    }

    @Test
    void aBasisStoredBeforeTheAnchorAndTitleWereKeptIsNotJudgedOnThem() {
        FindingKey w1 = f.key("301-W1");
        p.anchor(w1);
        PendingEdit proposed = p.propose(w1, title("Entries never expire"));
        assertThat(p.column(proposed, "basis_json")).contains("\"anchor\"");
        // As THR-2 stored it: no anchor, no title
        History.seed(
                f.db.dataSource(),
                rows -> rows.sql(
                                "UPDATE pending_edit SET basis_json = json_remove(basis_json, '$.anchor', '$.title') WHERE id = ?")
                        .param(proposed.id().value())
                        .update());
        assertThat(p.column(proposed, "basis_json")).doesNotContain("\"anchor\"");

        moveAnchor(w1, 32);

        assertThat(only(w1).stale()).isFalse();
    }

    // ------------------------------------------------------------------ C-1: the confirmation names what was shown

    @Test
    void theDigestIsTheSha256OfTheDifferencesEachEndedByALineFeed() {
        assertThat(PendingEdits.staleDigest(List.of()))
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
        // printf 'a\nb\n' | shasum -a 256
        assertThat(PendingEdits.staleDigest(List.of("a", "b")))
                .isEqualTo("911169ddaaf146aff539f58c26c489af3b892dff0fe283c1c264c65ae5aa59a2");
        // Order matters
        assertThat(PendingEdits.staleDigest(List.of("b", "a")))
                .isNotEqualTo(PendingEdits.staleDigest(List.of("a", "b")));
    }

    @Test
    void aConfirmationOfTheDifferencesShownAcceptsAndOneOfOthersIsStaleAgain() {
        FindingKey w1 = f.key("301-W1");
        PendingEdit proposed = p.propose(w1, new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        recorded(p.edits.changeSeverity(w1, Severity.BLOCKER, "joao"));
        List<String> shown = p.edits.proposal(proposed.id()).orElseThrow().changedSince();
        assertThat(shown).isNotEmpty();
        String digest = PendingEdits.staleDigest(shown);

        // The differences move after they were shown: a merge rewrites the severity
        History.seed(
                f.db.dataSource(),
                rows -> rows.sql("UPDATE finding SET current_severity = 'BLOCKER' WHERE key = ?")
                        .param(w1.value())
                        .update());
        List<String> now = p.edits.proposal(proposed.id()).orElseThrow().changedSince();
        assertThat(now).isNotEqualTo(shown);

        EditOutcome again = p.edits.accept(proposed.id(), "joao", true, Optional.of(digest));
        assertThat(again).isInstanceOfSatisfying(EditOutcome.Refused.class, r -> {
            assertThat(r.code()).contains(EditOutcome.PROPOSAL_STALE);
            assertThat(r.reasons()).hasSize(now.size());
        });
        assertThat(p.state(proposed)).isEqualTo(EditState.PROPOSED.name());

        PendingEdit accepted =
                recorded(p.edits.accept(proposed.id(), "joao", true, Optional.of(PendingEdits.staleDigest(now))));
        assertThat(accepted.id()).isEqualTo(proposed.id());
        assertThat(p.state(proposed)).isEqualTo(EditState.PENDING.name());
    }

    @Test
    void aDigestWithoutTheConfirmationNeverAccepts() {
        FindingKey w1 = f.key("301-W1");
        PendingEdit proposed = p.propose(w1, new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        recorded(p.edits.changeSeverity(w1, Severity.BLOCKER, "joao"));
        String digest = PendingEdits.staleDigest(
                p.edits.proposal(proposed.id()).orElseThrow().changedSince());

        EditOutcome outcome = p.edits.accept(proposed.id(), "joao", false, Optional.of(digest));

        assertThat(outcome)
                .isInstanceOfSatisfying(
                        EditOutcome.Refused.class, r -> assertThat(r.code()).contains(EditOutcome.PROPOSAL_STALE));
    }

    @Test
    void theProposalLookupAnswersOnlyAProposalWaiting() {
        FindingKey w1 = f.key("301-W1");
        PendingEdit proposed = p.propose(w1, new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        PendingEdit users = recorded(p.edits.editText(w1, title("Mine"), "joao"));

        assertThat(p.edits.proposal(proposed.id()))
                .hasValueSatisfying(x -> assertThat(x.edit().id()).isEqualTo(proposed.id()));
        assertThat(p.edits.proposal(users.id())).isEmpty();
        recorded(p.edits.reject(proposed.id(), "joao", Optional.empty()));
        assertThat(p.edits.proposal(proposed.id())).isEmpty();
    }
}
