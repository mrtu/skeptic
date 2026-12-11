package dev.joao.skeptic.findings.thread;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AskResult;
import dev.joao.skeptic.core.finding.ProposalSubmission;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.Proposal;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The proposals of an ask that ended without a reply hang from the {@code SYSTEM} message that says how it ended
 * (THR-5, the coordinator's request after THR-4), so the thread shows them beside a message rather than beside nothing.
 * The ask handler seals the job, then posts that message with the job.
 */
class AskSystemMessageTest {
    private static final String WHY = "OrgFilter checks the org on every path.";

    private final ThreadFixture f = new ThreadFixture();
    private final JobId job = JobId.of("01JF0000000000000000000009");
    private final JobId other = JobId.of("01JF000000000000000000000A");

    @AfterEach
    void close() {
        f.close();
    }

    private String propose(JobId by) {
        AskResult result = f.sink.propose(f.openScope(by), new ProposalSubmission.SeverityChange(Severity.NIT, WHY));
        assertThat(result).isInstanceOf(AskResult.Accepted.class);
        return ((AskResult.Accepted) result).id();
    }

    private String system(JobId by, String text) {
        PostOutcome posted = f.threads.post(
                f.open,
                Author.system(),
                text,
                Optional.empty(),
                Optional.of(by),
                Optional.of(ThreadFixture.HEAD),
                Optional.of(f.openQuestion));
        assertThat(posted).isInstanceOf(PostOutcome.Posted.class);
        return ((PostOutcome.Posted) posted).message().id();
    }

    private Optional<String> messageOf(String edit) {
        return f.edits.proposals(f.open).stream()
                .map(Proposal::edit)
                .filter(e -> e.id().value().equals(edit))
                .findFirst()
                .flatMap(PendingEdit::proposal)
                .flatMap(PendingEdit.Proposed::message);
    }

    @Test
    void theProposalsOfAJobThatGaveNoReplyAttachToItsSystemMessage() {
        String proposal = propose(job);
        f.sink.seal(job);
        assertThat(messageOf(proposal)).isEmpty();

        String said = system(job, "The agent gave no reply.");

        assertThat(messageOf(proposal)).contains(said);
    }

    @Test
    void aSystemMessageLeavesProposalsTheReplyCarriesAndOtherJobsAlone() {
        String replied = propose(job);
        f.sink.reply(f.openScope(job), "I propose a nit.");
        String reply = f.sink.seal(job).reply().orElseThrow().id();
        String others = propose(other);

        // The job's reply carried its proposal, then its budget ran out: the system message takes nothing from it
        system(job, "The agent stopped at its budget for one reply (BUDGET_EXCEEDED).");

        assertThat(messageOf(replied)).contains(reply);
        assertThat(messageOf(others)).isEmpty();
    }

    @Test
    void aSystemMessageWithNoJobAttachesNothing() {
        String proposal = propose(job);
        PostOutcome posted = f.threads.post(
                f.open,
                Author.system(),
                "Skeptic's own note.",
                Optional.empty(),
                Optional.empty(),
                Optional.of(ThreadFixture.HEAD),
                Optional.of(f.openQuestion));
        assertThat(posted).isInstanceOf(PostOutcome.Posted.class);

        assertThat(messageOf(proposal)).isEmpty();
    }

    @Test
    void aUserMessageNamingTheJobAttachesNothing() {
        String proposal = propose(job);
        f.sink.seal(job);
        PostOutcome posted = f.threads.post(
                f.open,
                Author.user("joao"),
                "And the cache?",
                Optional.empty(),
                Optional.of(job),
                Optional.of(ThreadFixture.HEAD),
                Optional.empty());
        assertThat(posted).isInstanceOf(PostOutcome.Posted.class);

        assertThat(messageOf(proposal)).isEmpty();
    }
}
