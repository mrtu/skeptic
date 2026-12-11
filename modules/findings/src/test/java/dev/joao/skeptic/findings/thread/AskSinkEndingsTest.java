package dev.joao.skeptic.findings.thread;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AskResult;
import dev.joao.skeptic.core.finding.ProposalSubmission;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.ClosedEdit;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditState;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The sink's part in the wave THR review's endings: the head on the agent's events (T1-4), the job's proposals lapsed
 * when its run is stopped (T4-2, T4-5), and the seal checked in the write's own transaction (T2-7).
 */
class AskSinkEndingsTest {
    private static final String WHY = "OrgFilter checks the org on every path.";
    private static final String LAPSE = "Skeptic stopped the agent's run (SANDBOX_INACTIVE), so this proposal lapsed";

    private final ThreadFixture f = new ThreadFixture();
    private final JobId job = JobId.of("01JF0000000000000000000009");
    private final JobId other = JobId.of("01JF000000000000000000000A");

    @AfterEach
    void close() {
        f.close();
    }

    private static String accepted(AskResult result) {
        assertThat(result).isInstanceOf(AskResult.Accepted.class);
        return ((AskResult.Accepted) result).id();
    }

    private List<FindingEvent> events(EventOperation operation) {
        return FindingsModule.events(f.db.dataSource(), f.ids).of(f.open, Optional.empty(), 50).stream()
                .filter(e -> e.operation() == operation)
                .toList();
    }

    @Test
    void theProposalAndTheAgentsMessageAreLoggedAtTheHeadTheJobPinned() {
        accepted(f.sink.propose(f.openScope(job), new ProposalSubmission.SeverityChange(Severity.NIT, WHY)));
        accepted(f.sink.reply(f.openScope(job), "I propose a nit."));
        f.sink.seal(job);

        assertThat(events(EventOperation.PROPOSAL_MADE))
                .singleElement()
                .satisfies(e -> assertThat(e.head()).contains(ThreadFixture.HEAD));
        assertThat(events(EventOperation.MESSAGE_POSTED))
                .filteredOn(e -> e.actor().equals(Actor.askJob(job)))
                .singleElement()
                .satisfies(e -> assertThat(e.head()).contains(ThreadFixture.HEAD));
    }

    @Test
    void lapsingAJobsProposalsClosesOnlyItsOwnStillWaiting() {
        String severity =
                accepted(f.sink.propose(f.openScope(job), new ProposalSubmission.SeverityChange(Severity.NIT, WHY)));
        String voiding = accepted(f.sink.propose(f.openScope(job), new ProposalSubmission.VoidFinding("Guarded", WHY)));
        String others = accepted(
                f.sink.propose(f.openScope(other), new ProposalSubmission.SeverityChange(Severity.BLOCKER, WHY)));
        // One of the job's own was decided already: it stays as the user left it
        f.edits.reject(EditId.of(voiding), "joao", Optional.empty());

        assertThat(f.edits.lapseProposals(job, LAPSE)).isEqualTo(1);

        assertThat(f.edits.proposals(f.open))
                .extracting(p -> p.edit().id().value())
                .containsExactly(others);
        List<ClosedEdit> closed = f.edits.closed(f.open);
        assertThat(closed)
                .filteredOn(c -> c.edit().id().value().equals(severity))
                .singleElement()
                .satisfies(c -> {
                    assertThat(c.state()).isEqualTo(EditState.REPLACED);
                    assertThat(c.reason()).contains(LAPSE);
                    assertThat(c.closedBy()).isEqualTo(job.value());
                });
        assertThat(closed)
                .filteredOn(c -> c.edit().id().value().equals(voiding))
                .singleElement()
                .satisfies(c -> assertThat(c.state()).isEqualTo(EditState.REJECTED));
        assertThat(events(EventOperation.PROPOSAL_LAPSED)).singleElement().satisfies(e -> {
            assertThat(e.actor()).isEqualTo(Actor.system());
            assertThat(e.reason()).contains(LAPSE);
            assertThat(e.refs().edit()).contains(EditId.of(severity));
        });
        // Nothing left to lapse
        assertThat(f.edits.lapseProposals(job, LAPSE)).isZero();
    }

    @Test
    void aRefusedProposalLeavesTheSharedTransactionClean() {
        // Refused inside the store's write, which joins the sink's transaction (T2-7)
        AskResult refused =
                f.sink.propose(f.openScope(job), new ProposalSubmission.SeverityChange(Severity.WARNING, WHY));

        assertThat(refused).isInstanceOf(AskResult.Rejected.class);
        assertThat(((AskResult.Rejected) refused).errors()).containsExactly("the finding is already a warning");
        accepted(f.sink.propose(f.openScope(job), new ProposalSubmission.SeverityChange(Severity.NIT, WHY)));
    }

    @Test
    void nothingIsStagedOrProposedOnceTheJobIsSealed() {
        f.sink.seal(job);

        AskResult reply = f.sink.reply(f.openScope(job), "late");
        AskResult proposal = f.sink.propose(f.openScope(job), new ProposalSubmission.SeverityChange(Severity.NIT, WHY));

        assertThat(reply)
                .isInstanceOfSatisfying(
                        AskResult.Rejected.class,
                        r -> assertThat(r.errors())
                                .containsExactly("this reply has ended: nothing more can be added to it"));
        assertThat(proposal)
                .isInstanceOfSatisfying(
                        AskResult.Rejected.class,
                        r -> assertThat(r.errors())
                                .containsExactly("this reply has ended: nothing more can be added to it"));
        assertThat(f.edits.proposals(f.open)).isEmpty();
        assertThat(f.threads.size(f.open)).isEqualTo(1);
    }
}
