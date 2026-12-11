package dev.joao.skeptic.findings.thread;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.AskResult;
import dev.joao.skeptic.core.finding.ProposalSubmission;
import dev.joao.skeptic.core.finding.SealedAsk;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.EditState;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.Proposal;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.internal.AnchorRows;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * What the store's sink does beyond the contract: the reply reaches the thread only at the seal, as the job's, with
 * the head and the message it answers, and the proposals are proposed edits of the scope's finding, attached to it.
 */
class AskSinkStoreTest {
    private static final String WHY = "OrgFilter checks the org on every path.";

    private final ThreadFixture f = new ThreadFixture();
    private final JobId job = JobId.of("01JF0000000000000000000009");

    @AfterEach
    void close() {
        f.close();
    }

    private static String accepted(AskResult result) {
        assertThat(result).isInstanceOf(AskResult.Accepted.class);
        return ((AskResult.Accepted) result).id();
    }

    private List<FindingEvent> events() {
        return FindingsModule.events(f.db.dataSource(), f.ids).of(f.open, Optional.empty(), 50);
    }

    @Test
    void theReplyReachesTheThreadOnlyWhenTheJobIsSealed() {
        accepted(f.sink.reply(f.openScope(job), "first"));
        String id = accepted(f.sink.reply(f.openScope(job), "Agreed: see `OrgFilter.java:41`."));
        assertThat(f.threads.size(f.open)).isEqualTo(1);

        f.sink.seal(job);

        ThreadMessage reply = f.threads.of(f.open).getLast();
        assertThat(reply.id()).isEqualTo(id);
        assertThat(reply.author()).isEqualTo(Author.agent());
        assertThat(reply.text()).isEqualTo("Agreed: see `OrgFilter.java:41`.");
        assertThat(reply.job()).contains(job);
        assertThat(reply.head()).contains(ThreadFixture.HEAD);
        assertThat(reply.replyTo()).contains(f.openQuestion);
        assertThat(f.threads.size(f.open)).isEqualTo(2);
        FindingEvent posted = events().getFirst();
        assertThat(posted.operation()).isEqualTo(EventOperation.MESSAGE_POSTED);
        assertThat(posted.actor()).isEqualTo(Actor.askJob(job));
        assertThat(posted.refs().message()).contains(id);
    }

    @Test
    void aProposalIsAProposedEditByTheAgentAttachedToTheReplyAtTheSeal() {
        String severity =
                accepted(f.sink.propose(f.openScope(job), new ProposalSubmission.SeverityChange(Severity.NIT, WHY)));
        AnchorInput related = new AnchorInput(
                Side.HEAD,
                RepoPath.of("OrgFilter.java"),
                LineRange.of(41, 47),
                "if (org == null) reject();",
                AnchorRole.RELATED);
        String evidence = accepted(f.sink.propose(
                f.openScope(job),
                new ProposalSubmission.Evidence(
                        List.of(related), Optional.of("Also read by OrgFilter"), Optional.empty(), WHY)));
        assertThat(f.edits.pending(f.open)).isEmpty();

        List<Proposal> proposals = f.edits.proposals(f.open);
        assertThat(proposals).extracting(p -> p.edit().id().value()).containsExactly(severity, evidence);
        PendingEdit first = proposals.getFirst().edit();
        assertThat(first.by()).isEqualTo("agent");
        assertThat(first.proposal()).hasValueSatisfying(p -> {
            assertThat(p.job()).isEqualTo(job);
            assertThat(p.rationale()).isEqualTo(WHY);
            assertThat(p.message()).isEmpty();
        });
        assertThat(first.payload()).isEqualTo(new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT));
        EditPayload.Text text = (EditPayload.Text) proposals.get(1).edit().payload();
        assertThat(text.what()).contains("Also read by OrgFilter");
        assertThat(text.anchors()).singleElement().satisfies(a -> {
            assertThat(a.commit()).isEqualTo(ThreadFixture.HEAD);
            assertThat(a.role()).isEqualTo(AnchorRole.RELATED);
            assertThat(a.quotedSha256()).isEqualTo(AnchorRows.sha256("if (org == null) reject();"));
        });
        assertThat(events().getFirst().operation()).isEqualTo(EventOperation.PROPOSAL_MADE);
        assertThat(events().getFirst().actor()).isEqualTo(Actor.askJob(job));

        String reply = accepted(f.sink.reply(f.openScope(job), "I propose a nit."));
        SealedAsk sealed = f.sink.seal(job);

        assertThat(sealed.reply()).contains(new SealedAsk.Reply(reply, "I propose a nit."));
        assertThat(f.edits.proposals(f.open))
                .allSatisfy(p ->
                        assertThat(p.edit().proposal().orElseThrow().message()).contains(reply));
        assertThat(f.edits.proposals(f.open))
                .allSatisfy(p -> assertThat(p.stale()).isFalse());
    }

    @Test
    void aReopenProposalCarriesTheStoredTextAndTheRationaleAsItsReason() {
        String id = accepted(
                f.sink.propose(f.closedScope(job), new ProposalSubmission.Reopen("The size check\nonly logs.")));

        PendingEdit edit = f.edits.proposals(f.closed).getFirst().edit();
        assertThat(edit.id().value()).isEqualTo(id);
        EditPayload.Accept reopen = (EditPayload.Accept) edit.payload();
        assertThat(reopen.reopens()).contains("The size check only logs.");
        assertThat(reopen.text().what()).isEqualTo("The map grows with every tenant.");
        assertThat(edit.proposal().orElseThrow().rationale()).isEqualTo("The size check\nonly logs.");
    }

    @Test
    void aJobsScopeIsItsFindingsPr() {
        var otherPr = new dev.joao.skeptic.core.finding.AskScope(
                job,
                dev.joao.skeptic.core.model.PrNumber.of(302),
                ThreadFixture.BASE,
                ThreadFixture.HEAD,
                f.open,
                f.openQuestion);
        assertThat(f.sink.reply(otherPr, "hello")).isInstanceOf(AskResult.Rejected.class);
        assertThat(f.sink.propose(otherPr, new ProposalSubmission.SeverityChange(Severity.NIT, WHY)))
                .isInstanceOf(AskResult.Rejected.class);
        assertThat(f.edits.proposals(f.open)).isEmpty();
    }

    @Test
    void aProposalIsNeverPendingUntilAccepted() {
        accepted(f.sink.propose(
                f.openScope(job),
                new ProposalSubmission.Text(Map.of(ProposalSubmission.Field.TITLE, "Missing org scope"), WHY)));
        assertThat(f.edits.pending(ThreadFixture.PR)).isEmpty();
        assertThat(f.edits.closed(ThreadFixture.PR)).isEmpty();
        assertThat(f.db.jdbc()
                        .sql("SELECT state FROM pending_edit")
                        .query(String.class)
                        .single())
                .isEqualTo(EditState.PROPOSED.name());
    }
}
