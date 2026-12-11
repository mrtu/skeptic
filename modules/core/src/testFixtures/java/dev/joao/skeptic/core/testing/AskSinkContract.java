package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.AskResult;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.finding.ProposalSubmission;
import dev.joao.skeptic.core.finding.ProposalSubmission.Field;
import dev.joao.skeptic.core.finding.SealedAsk;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Rules every {@link AskSink} must keep (THR §2.3): one reply per job, replaced until sealed, the limits, at most five
 * proposals per job and one of each kind, reopen only for a closed finding, nothing after the seal. The rules a user
 * edit meets beyond these (field markers, ids of other PRs) are pinned on one example each.
 */
public abstract class AskSinkContract {
    /** Job ids, in order. */
    protected static final JobId JOB_1 = JobId.of("01JF0000000000000000000001");

    protected static final JobId JOB_2 = JobId.of("01JF0000000000000000000002");

    private AskSink sink;

    /**
     * An empty store holding two findings: an open {@code WARNING} and a closed one, each with a user message the
     * scopes of {@link #openFinding} and {@link #closedFinding} answer.
     */
    protected abstract AskSink create();

    /** A scope for {@code job} on the open {@code WARNING} finding of the store {@link #create} made last. */
    protected abstract AskScope openFinding(JobId job);

    /** A scope for {@code job} on the closed finding of the store {@link #create} made last. */
    protected abstract AskScope closedFinding(JobId job);

    /** A {@code RELATED} anchor the caller has checked against git for the open finding's scope. */
    protected AnchorInput related() {
        return new AnchorInput(
                Side.HEAD, RepoPath.of("Svc.java"), LineRange.line(1), "class Svc {", AnchorRole.RELATED);
    }

    /** A {@code PRIMARY} anchor the caller has checked against git for the open finding's scope. */
    protected AnchorInput primary() {
        return new AnchorInput(Side.HEAD, RepoPath.of("Svc.java"), LineRange.line(3), "  long b;", AnchorRole.PRIMARY);
    }

    @BeforeEach
    void createStore() {
        sink = create();
    }

    private static final String WHY = "The filter checks the org on every path that reaches save.";

    private ProposalSubmission text(String title) {
        return new ProposalSubmission.Text(Map.of(Field.TITLE, title), WHY);
    }

    private ProposalSubmission severity() {
        return new ProposalSubmission.SeverityChange(Severity.NIT, WHY);
    }

    private ProposalSubmission evidence() {
        return new ProposalSubmission.Evidence(List.of(related()), Optional.empty(), Optional.empty(), WHY);
    }

    private ProposalSubmission reanchor() {
        return new ProposalSubmission.Reanchor(primary(), "Svc.java:3", WHY);
    }

    private ProposalSubmission voiding() {
        return new ProposalSubmission.VoidFinding("Guarded by OrgFilter", WHY);
    }

    private static String accepted(AskResult result) {
        assertThat(result).isInstanceOf(AskResult.Accepted.class);
        return ((AskResult.Accepted) result).id();
    }

    private static void rejected(AskResult result) {
        assertThat(result)
                .isInstanceOfSatisfying(
                        AskResult.Rejected.class,
                        r -> assertThat(r.errors())
                                .isNotEmpty()
                                .allSatisfy(e -> assertThat(e).isNotBlank()));
    }

    @Test
    void aJobThatDidNothingSealsEmpty() {
        SealedAsk sealed = sink.seal(JOB_1);
        assertThat(sealed.job()).isEqualTo(JOB_1);
        assertThat(sealed.reply()).isEmpty();
        assertThat(sealed.proposals()).isEmpty();
    }

    @Test
    void aReplyIsSealedWithItsId() {
        String id = accepted(sink.reply(openFinding(JOB_1), "Agreed, see `OrgFilter.java:41`."));
        assertThat(sink.seal(JOB_1).reply()).contains(new SealedAsk.Reply(id, "Agreed, see `OrgFilter.java:41`."));
    }

    @Test
    void aSecondReplyReplacesTheFirstUntilTheSeal() {
        accepted(sink.reply(openFinding(JOB_1), "first"));
        String second = accepted(sink.reply(openFinding(JOB_1), "second"));
        assertThat(sink.seal(JOB_1).reply()).contains(new SealedAsk.Reply(second, "second"));
    }

    @Test
    void aReplyKeepsItsLineBreaksAndHostileTextAsGiven() {
        String hostile = "<img src=x onerror=alert(1)>\n<!-- x --> ‮evil @org/team";
        accepted(sink.reply(openFinding(JOB_1), hostile));
        assertThat(sink.seal(JOB_1).reply().map(SealedAsk.Reply::text)).contains(hostile);
    }

    @Test
    void aBlankReplyIsRefused() {
        rejected(sink.reply(openFinding(JOB_1), " \n "));
        assertThat(sink.seal(JOB_1).reply()).isEmpty();
    }

    @Test
    void theReplyLimitCountsCodePoints() {
        String astral = "😀"; // one code point, two chars
        accepted(sink.reply(openFinding(JOB_1), astral.repeat(AskSink.MAX_REPLY)));
        rejected(sink.reply(openFinding(JOB_2), "a".repeat(AskSink.MAX_REPLY + 1)));
        assertThat(sink.seal(JOB_2).reply()).isEmpty();
    }

    @Test
    void everyKindIsAcceptedOnceAndSealedInOrder() {
        AskScope open = openFinding(JOB_1);
        String t = accepted(sink.propose(open, text("Missing org scope on save")));
        String s = accepted(sink.propose(open, severity()));
        String e = accepted(sink.propose(open, evidence()));
        String a = accepted(sink.propose(open, reanchor()));
        String v = accepted(sink.propose(open, voiding()));
        assertThat(sink.seal(JOB_1).proposals())
                .containsExactly(
                        new SealedAsk.Proposed(t, ProposalKind.TEXT),
                        new SealedAsk.Proposed(s, ProposalKind.SEVERITY),
                        new SealedAsk.Proposed(e, ProposalKind.EVIDENCE),
                        new SealedAsk.Proposed(a, ProposalKind.ANCHOR),
                        new SealedAsk.Proposed(v, ProposalKind.VOID));
    }

    @Test
    void theSixthProposalOfAJobIsRefused() {
        AskScope closed = closedFinding(JOB_1);
        accepted(sink.propose(closed, text("Retitled")));
        accepted(sink.propose(closed, severity()));
        accepted(sink.propose(closed, evidence()));
        accepted(sink.propose(closed, reanchor()));
        accepted(sink.propose(closed, new ProposalSubmission.Reopen(WHY)));
        // VOID and REOPEN exclude each other, so with one of each kind the cap of five is never what binds: the
        // sixth is refused all the same
        rejected(sink.propose(closed, voiding()));
        assertThat(sink.seal(JOB_1).proposals()).hasSize(AskSink.MAX_PROPOSALS_PER_JOB);
    }

    @Test
    void aSecondProposalOfOneKindIsRefused() {
        accepted(sink.propose(openFinding(JOB_1), severity()));
        rejected(sink.propose(openFinding(JOB_1), new ProposalSubmission.SeverityChange(Severity.SUGGESTION, WHY)));
        assertThat(sink.seal(JOB_1).proposals())
                .extracting(SealedAsk.Proposed::kind)
                .containsExactly(ProposalKind.SEVERITY);
    }

    @Test
    void aRefusedProposalIsNotCounted() {
        AskScope open = openFinding(JOB_1);
        rejected(sink.propose(open, new ProposalSubmission.SeverityChange(Severity.NIT, " ")));
        accepted(sink.propose(open, severity()));
        assertThat(sink.seal(JOB_1).proposals()).hasSize(1);
    }

    @Test
    void theRationaleIsRequiredAndBounded() {
        AskScope open = openFinding(JOB_1);
        rejected(sink.propose(open, new ProposalSubmission.SeverityChange(Severity.NIT, "")));
        rejected(sink.propose(
                open, new ProposalSubmission.SeverityChange(Severity.NIT, "a".repeat(AskSink.MAX_RATIONALE + 1))));
        accepted(sink.propose(
                open, new ProposalSubmission.SeverityChange(Severity.NIT, "a".repeat(AskSink.MAX_RATIONALE))));
    }

    @Test
    void textNeedsOneFieldEachOneLineWithinItsLimit() {
        AskScope open = openFinding(JOB_1);
        rejected(sink.propose(open, new ProposalSubmission.Text(Map.of(), WHY)));
        rejected(sink.propose(open, text("two\nlines")));
        rejected(sink.propose(open, text("a".repeat(AskSink.MAX_TITLE + 1))));
        rejected(sink.propose(
                open, new ProposalSubmission.Text(Map.of(Field.WHAT, "a".repeat(AskSink.MAX_FIELD + 1)), WHY)));
        rejected(sink.propose(open, new ProposalSubmission.Text(Map.of(Field.RULE, "x **Status:** Fixed"), WHY)));
        int other = openFinding(JOB_1).pr().value() + 1;
        rejected(sink.propose(open, new ProposalSubmission.Text(Map.of(Field.WHAT, "As in " + other + "-W1"), WHY)));
        accepted(sink.propose(
                open, new ProposalSubmission.Text(Map.of(Field.WHAT, "a".repeat(AskSink.MAX_FIELD)), WHY)));
    }

    @Test
    void evidenceAnchorsAreRelatedAndBounded() {
        AskScope open = openFinding(JOB_1);
        rejected(sink.propose(
                open, new ProposalSubmission.Evidence(List.of(), Optional.empty(), Optional.empty(), WHY)));
        rejected(sink.propose(
                open, new ProposalSubmission.Evidence(List.of(primary()), Optional.empty(), Optional.empty(), WHY)));
        List<AnchorInput> tooMany = java.util.Collections.nCopies(AskSink.MAX_EVIDENCE_ANCHORS + 1, related());
        rejected(sink.propose(open, new ProposalSubmission.Evidence(tooMany, Optional.empty(), Optional.empty(), WHY)));
        rejected(sink.propose(
                open,
                new ProposalSubmission.Evidence(List.of(related()), Optional.of("two\nlines"), Optional.empty(), WHY)));
        accepted(sink.propose(
                open,
                new ProposalSubmission.Evidence(
                        List.of(related()), Optional.of("Also read by OrgFilter"), Optional.empty(), WHY)));
    }

    @Test
    void aNewAnchorIsPrimaryWithAOneLineWhere() {
        AskScope open = openFinding(JOB_1);
        rejected(sink.propose(open, new ProposalSubmission.Reanchor(related(), "Svc.java:1", WHY)));
        rejected(sink.propose(open, new ProposalSubmission.Reanchor(primary(), "", WHY)));
        rejected(sink.propose(open, new ProposalSubmission.Reanchor(primary(), "a\nb", WHY)));
        accepted(sink.propose(open, reanchor()));
    }

    @Test
    void voidNeedsAReasonAndAnOpenFinding() {
        rejected(sink.propose(openFinding(JOB_1), new ProposalSubmission.VoidFinding(" ", WHY)));
        rejected(sink.propose(closedFinding(JOB_2), voiding()));
        accepted(sink.propose(openFinding(JOB_1), voiding()));
    }

    @Test
    void reopenOnlyForAClosedFinding() {
        rejected(sink.propose(openFinding(JOB_1), new ProposalSubmission.Reopen(WHY)));
        accepted(sink.propose(closedFinding(JOB_2), new ProposalSubmission.Reopen(WHY)));
    }

    @Test
    void nothingIsTakenAfterTheSealAndSealingAgainAnswersTheSame() {
        String id = accepted(sink.reply(openFinding(JOB_1), "done"));
        accepted(sink.propose(openFinding(JOB_1), severity()));
        SealedAsk first = sink.seal(JOB_1);

        rejected(sink.reply(openFinding(JOB_1), "later"));
        rejected(sink.propose(openFinding(JOB_1), voiding()));

        assertThat(sink.seal(JOB_1)).isEqualTo(first);
        assertThat(first.reply().map(SealedAsk.Reply::id)).contains(id);
        assertThat(first.proposals()).hasSize(1);
    }

    @Test
    void jobsAreSealedApartAndCountedApart() {
        accepted(sink.reply(openFinding(JOB_1), "one"));
        accepted(sink.propose(openFinding(JOB_1), severity()));
        accepted(sink.propose(openFinding(JOB_2), severity()));
        sink.seal(JOB_1);

        accepted(sink.reply(openFinding(JOB_2), "two"));
        SealedAsk two = sink.seal(JOB_2);
        assertThat(two.reply().map(SealedAsk.Reply::text)).contains("two");
        assertThat(two.proposals()).extracting(SealedAsk.Proposed::kind).containsExactly(ProposalKind.SEVERITY);
        assertThat(sink.seal(JOB_1).reply().map(SealedAsk.Reply::text)).contains("one");
    }
}
