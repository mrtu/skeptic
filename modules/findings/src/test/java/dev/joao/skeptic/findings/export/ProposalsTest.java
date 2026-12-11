package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static dev.joao.skeptic.findings.export.ProposalFixture.WHY;
import static dev.joao.skeptic.findings.export.ProposalFixture.refused;
import static dev.joao.skeptic.findings.export.ProposalFixture.title;
import static dev.joao.skeptic.findings.export.ProposalFixture.what;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.ClosedEdit;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditOrigin;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.EditState;
import dev.joao.skeptic.findings.edits.HumanFinding;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.Proposal;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The agent's proposals in the store (finding-threads §3): the rules a user edit meets, the limits per job, accept and
 * reject, staleness, and lapses at a merge.
 */
class ProposalsTest {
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

    private FindingEvent newest(FindingKey finding) {
        return FindingsModule.events(f.db.dataSource(), f.ids)
                .of(finding, Optional.empty(), 1)
                .getFirst();
    }

    private EditOutcome propose(FindingKey finding, EditPayload payload) {
        return p.edits.propose(finding, payload, WHY, p.job, Optional.empty());
    }

    @Test
    void everyRefusalOfAUsersEditIsAProposalsWithTheSameWords() {
        FindingKey w1 = f.key("301-W1");
        List<EditPayload.Text> bad = List.of(
                title("two\nlines"),
                title("a".repeat(201)),
                what("Read **Status:** Fixed"),
                what("As in 302-W1"),
                what("As in 301-W9"),
                what("a · b"),
                what("x".repeat(2_001)));
        for (EditPayload.Text text : bad) {
            List<String> user = refused(p.edits.editText(w1, text, "joao"));
            assertThat(refused(propose(w1, text))).as(text.toString()).isEqualTo(user);
        }
        List<String> userVoid = refused(p.edits.voidFinding(w1, "two\nlines", "joao"));
        assertThat(refused(propose(w1, new EditPayload.VoidFinding("two\nlines"))))
                .isEqualTo(userVoid);
        assertThat(p.edits.proposals(PR)).isEmpty();
    }

    @Test
    void aProposalNeedsARationaleWithinItsLimit() {
        FindingKey w1 = f.key("301-W1");
        assertThat(refused(p.edits.propose(w1, title("T"), " \n", p.job, Optional.empty())))
                .containsExactly("the rationale is blank: say why the finding should change");
        assertThat(refused(p.edits.propose(w1, title("T"), "é".repeat(1_001), p.job, Optional.empty())))
                .containsExactly("the rationale has 1001 characters, the most is 1000");
        PendingEdit kept =
                recorded(p.edits.propose(w1, title("T"), "line one\nline two\u0007", p.job, Optional.empty()));
        assertThat(kept.proposal().orElseThrow().rationale()).isEqualTo("line one\nline two");
    }

    @Test
    void aJobMakesAtMostFiveProposalsAndOneOfEachKind() {
        FindingKey w1 = f.key("301-W1");
        p.propose(w1, title("Entries never expire"));
        assertThat(refused(propose(w1, title("Again"))))
                .containsExactly("this reply has a propose_text proposal already, one of each kind");

        p.propose(w1, new EditPayload.SeverityChange(Severity.WARNING, Severity.BLOCKER));
        p.propose(
                w1,
                new EditPayload.Text(
                        Optional.empty(),
                        Optional.empty(),
                        Optional.of("Also read by the loader"),
                        Optional.empty(),
                        Optional.empty(),
                        List.of(p.anchor(3, 4, AnchorRole.RELATED))));
        p.propose(w1, EditPayload.Text.reanchor("`SettingsCache.java:5-6`", p.anchor(5, 6, AnchorRole.PRIMARY)));
        p.propose(w1, new EditPayload.VoidFinding("Guarded by the loader"));
        assertThat(p.edits.proposals(w1))
                .extracting(Proposal::kind)
                .containsExactly(
                        ProposalKind.TEXT,
                        ProposalKind.SEVERITY,
                        ProposalKind.EVIDENCE,
                        ProposalKind.ANCHOR,
                        ProposalKind.VOID);

        // The sixth, on another finding, is refused all the same: the limit is the job's
        assertThat(refused(propose(f.key("301-W2"), new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT))))
                .contains("this reply has 5 proposals already, the most one reply may make");
        // A rejected or accepted proposal still counts: the job made it
        recorded(p.edits.reject(p.edits.proposals(w1).getFirst().edit().id(), "joao", Optional.empty()));
        assertThat(refused(propose(f.key("301-W2"), title("Bounded")))).hasSize(2);
        // Another job has its own five
        p.propose(JobId.of(f.ids.next()), w1, title("Another job"));
    }

    @Test
    void aVoidIsOfAnOpenFindingAndAReopenOfAClosedOneWhoseTextSkepticKept() {
        FindingKey w5 = p.closedFinding(false);
        assertThat(refused(propose(w5, new EditPayload.VoidFinding("Gone"))))
                .containsExactly("the finding is fixed: only an open finding can be voided");
        assertThat(refused(
                        propose(f.key("301-W1"), EditPayload.Accept.reopen(ExportFixture.text("x"), "It came back"))))
                .containsExactly("the finding is open: only a closed finding can be reopened");
        // 301-W5 was fixed before Skeptic ever saw its block
        assertThat(refused(propose(w5, EditPayload.Accept.reopen(ExportFixture.text("x"), "back"))))
                .singleElement()
                .asString()
                .startsWith("Skeptic kept no copy of this finding's text");
        assertThat(refused(
                        propose(f.key("301-W1"), new EditPayload.SeverityChange(Severity.WARNING, Severity.WARNING))))
                .containsExactly("the finding is already a warning");
    }

    @Test
    void anAcceptedProposalIsTheUsersPendingEditAndReplacesTheirsOfItsKind() {
        FindingKey w1 = f.key("301-W1");
        PendingEdit users = recorded(p.edits.editText(w1, what("The user's What"), "joao"));
        PendingEdit proposed = p.propose(w1, title("Entries never expire"));
        assertThat(p.edits.pending(w1)).containsExactly(users);

        PendingEdit accepted = recorded(p.edits.accept(proposed.id(), " joao ", false));

        assertThat(accepted.id()).isEqualTo(proposed.id());
        assertThat(accepted.by()).isEqualTo("joao");
        assertThat(accepted.origin()).isEqualTo(EditOrigin.AGENT_PROPOSAL);
        assertThat(accepted.payload())
                .isEqualTo(new EditPayload.Text(
                        Optional.of("Entries never expire"),
                        Optional.empty(),
                        Optional.of("The user's What"),
                        Optional.empty(),
                        Optional.empty()));
        assertThat(p.edits.pending(w1)).containsExactly(accepted);
        assertThat(p.edits.proposals(w1)).isEmpty();
        assertThat(p.state(users)).isEqualTo("REPLACED");
        assertThat(p.column(accepted, "decided_by")).isEqualTo("joao");
        assertThat(newest(w1).operation()).isEqualTo(EventOperation.PROPOSAL_ACCEPTED);
        assertThat(newest(w1).actor()).isEqualTo(Actor.user("joao"));
        assertThat(newest(w1).refs().edit()).contains(proposed.id());

        assertThat(refused(p.edits.accept(proposed.id(), "joao", false)))
                .containsExactly("the edit is pending, not a proposal waiting");
    }

    @Test
    void anAcceptedSeverityReplacesTheUsersSeverityEdit() {
        FindingKey w1 = f.key("301-W1");
        PendingEdit users = recorded(p.edits.changeSeverity(w1, Severity.BLOCKER, "joao"));
        PendingEdit proposed = p.propose(w1, new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));

        PendingEdit accepted = recorded(p.edits.accept(proposed.id(), "joao", true));

        assertThat(accepted.payload()).isEqualTo(new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        assertThat(p.state(users)).isEqualTo("REPLACED");
        assertThat(p.edits.pending(w1)).extracting(PendingEdit::kind).containsExactly(EditKind.SEVERITY);
    }

    @Test
    void aRejectionKeepsTheReasonAndWritesItsEvent() {
        FindingKey w1 = f.key("301-W1");
        PendingEdit proposed = p.propose(w1, title("Entries never expire"));

        PendingEdit rejected = recorded(p.edits.reject(proposed.id(), "joao", Optional.of("Not\u0000 what I meant")));

        assertThat(rejected.id()).isEqualTo(proposed.id());
        assertThat(p.edits.proposals(w1)).isEmpty();
        assertThat(p.edits.pending(w1)).isEmpty();
        ClosedEdit closed = p.edits.closed(w1).getFirst();
        assertThat(closed.state()).isEqualTo(EditState.REJECTED);
        assertThat(closed.rejectReason()).contains("Not what I meant");
        assertThat(closed.closedBy()).isEqualTo("joao");
        assertThat(closed.lapsed()).isFalse();
        FindingEvent event = newest(w1);
        assertThat(event.operation()).isEqualTo(EventOperation.PROPOSAL_REJECTED);
        assertThat(event.reason()).contains("Not what I meant");
        assertThat(refused(p.edits.accept(proposed.id(), "joao", true)))
                .containsExactly("the edit is rejected, not a proposal waiting");
        assertThat(refused(p.edits.reject(proposed.id(), "joao", Optional.empty())))
                .containsExactly("the edit is rejected, not a proposal waiting");
    }

    @Test
    void aProposalIsMadeAsTheJobsEvent() {
        FindingKey w1 = f.key("301-W1");
        PendingEdit proposed = p.propose(w1, title("Entries never expire"));
        FindingEvent event = newest(w1);
        assertThat(event.operation()).isEqualTo(EventOperation.PROPOSAL_MADE);
        assertThat(event.actor()).isEqualTo(Actor.askJob(p.job));
        assertThat(event.refs().edit()).contains(proposed.id());
        assertThat(event.refs().job()).contains(p.job);
    }

    @Test
    void aMergeThatChangesTheFindingMakesItsProposalsStale() {
        FindingKey w1 = f.key("301-W1");
        PendingEdit proposed = p.propose(w1, new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        assertThat(p.edits.proposals(w1).getFirst().stale()).isFalse();

        p.merge(f.fixtureText().replace("Entries stay until the process restarts.", "Entries never leave."));

        Proposal stale = p.edits.proposals(w1).getFirst();
        assertThat(stale.changedSince()).containsExactly("its text in the review file changed");
        EditOutcome.Refused refusal = (EditOutcome.Refused) p.edits.accept(proposed.id(), "joao", false);
        assertThat(refusal.refusal()).isEqualTo(EditOutcome.Refusal.CONFLICT);
        assertThat(refusal.code()).contains(EditOutcome.PROPOSAL_STALE);
        assertThat(refusal.reasons()).singleElement().asString().contains("its text in the review file changed");
        assertThat(p.edits.proposals(w1)).hasSize(1);

        recorded(p.edits.accept(proposed.id(), "joao", true));
        assertThat(p.edits.pending(w1)).extracting(PendingEdit::id).containsExactly(proposed.id());
    }

    @Test
    void aMergeThatChangesTheSeverityOrAUserEditOfTheKindMakesItStale() {
        FindingKey w1 = f.key("301-W1");
        p.propose(w1, title("Entries never expire"));
        p.propose(w1, new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        PendingEdit users = recorded(p.edits.changeSeverity(w1, Severity.BLOCKER, "joao"));

        assertThat(p.edits.proposals(w1))
                .extracting(Proposal::changedSince)
                .containsExactly(List.of(), List.of("a severity edit was made since"));

        recorded(p.edits.undo(users.id(), "joao"));
        assertThat(p.edits.proposals(w1))
                .allSatisfy(pr -> assertThat(pr.stale()).isFalse());
    }

    @Test
    void aMergeThatClosesTheFindingLapsesItsProposalsButAReopen() {
        FindingKey w2 = f.key("301-W2");
        FindingKey w1 = f.key("301-W1");
        PendingEdit severity = p.propose(w2, new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        PendingEdit voiding = p.propose(w2, new EditPayload.VoidFinding("Bounded elsewhere"));
        PendingEdit other = p.propose(w1, title("Entries never expire"));
        FindingKey w5 = p.closedFinding(true);
        JobId later = JobId.of(f.ids.next());
        PendingEdit reopen = p.propose(later, w5, EditPayload.Accept.reopen(ExportFixture.text("x"), "It is back"));
        PendingEdit retitle = p.propose(later, w5, title("Read once"));

        p.merge(MergeStatusTest.w2Fixed(f.fileText()));

        assertThat(p.state(severity)).isEqualTo("REPLACED");
        assertThat(p.state(voiding)).isEqualTo("REPLACED");
        assertThat(p.column(severity, "closed_reason"))
                .isEqualTo("the review closed the finding (fixed), so this proposal lapsed");
        assertThat(p.edits.closed(w2)).allSatisfy(c -> assertThat(c.lapsed()).isTrue());
        // In a scope of its own inside the merge's: the lapse, then the merge
        assertThat(FindingsModule.events(f.db.dataSource(), f.ids).of(w2, Optional.empty(), 2))
                .extracting(FindingEvent::operation)
                .containsExactly(EventOperation.MERGED, EventOperation.PROPOSAL_LAPSED);
        // Proposals of findings the merge did not close stay, a reopen and one made of a finding already closed too
        assertThat(p.state(other)).isEqualTo("PROPOSED");
        assertThat(p.state(reopen)).isEqualTo("PROPOSED");
        assertThat(p.state(retitle)).isEqualTo("PROPOSED");
    }

    @Test
    void aMergeThatOpensAClosedFindingAgainLapsesItsReopen() {
        p.voidS1();
        FindingKey s1 = f.key("301-S1");
        PendingEdit reopen = p.propose(s1, EditPayload.Accept.reopen(ExportFixture.text("x"), "It is back"));

        p.merge(f.fixtureText());

        assertThat(p.state(reopen)).isEqualTo("REPLACED");
        assertThat(p.column(reopen, "closed_reason"))
                .isEqualTo("the review opened the finding again, so this reopen lapsed");
    }

    @Test
    void aReopenTheLinterRefusesNeedsANewIdAndTheOfferIsTheStoredFinding() {
        p.voidS1();
        FindingKey s1 = f.key("301-S1");
        p.anchor(s1);
        ProposalFixture refusing = new ProposalFixture(f, ReopenProbe.refusing());
        PendingEdit reopen = refusing.propose(s1, EditPayload.Accept.reopen(ExportFixture.text("x"), "It is back"));
        assertThat(((EditPayload.Accept) reopen.payload()).text().what())
                .isEqualTo("The key concatenates tenant and name.");

        EditOutcome.Refused refusal = (EditOutcome.Refused) refusing.edits.accept(reopen.id(), "joao", false);

        assertThat(refusal.code()).contains(EditOutcome.REOPEN_NEEDS_NEW_ID);
        assertThat(refusal.reasons()).singleElement().asString().contains("301-S1", "new id");
        HumanFinding offer = refusing.edits.reopenAsNew(s1).orElseThrow();
        assertThat(offer.text().what()).isEqualTo("Reopens 301-S1. The key concatenates tenant and name.");
        assertThat(offer.text().title()).isEqualTo("Settings key is a string");
        assertThat(offer.severity()).isEqualTo(Severity.SUGGESTION);
        assertThat(refusing.edits.reopenAsNew(f.key("301-W1"))).isEmpty();

        PendingEdit accepted = recorded(p.edits.accept(reopen.id(), "joao", false));
        assertThat(accepted.kind()).isEqualTo(EditKind.REOPEN);
        // A finding with a reopen pending takes the user's text edits, written with it
        recorded(p.edits.editText(s1, title("String keys collide"), "joao"));
    }

    @Test
    void anEditStoredBeforeProposalsIsTheUsers() {
        FindingKey w1 = f.key("301-W1");
        String id = f.ids.next();
        dev.joao.skeptic.findings.testing.History.seed(
                f.db.dataSource(),
                rows -> rows.sql("""
                        INSERT INTO pending_edit (id, pr_number, finding_key, kind, payload_json, created_by, created_at,
                            state)
                        VALUES (?, 301, ?, 'VOID', '{"reason":"old"}', 'joao', '2026-03-01T00:00:00Z', 'PENDING')
                        """).param(id).param(w1.value()).update());

        PendingEdit old = p.edits.pending(w1).getFirst();
        assertThat(old.origin()).isEqualTo(EditOrigin.USER);
        assertThat(old.proposal()).isEmpty();
        assertThat(p.edits.proposals(w1)).isEmpty();
    }
}
