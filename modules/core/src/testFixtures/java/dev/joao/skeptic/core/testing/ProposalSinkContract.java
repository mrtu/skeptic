package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.overlay.ProposalResult;
import dev.joao.skeptic.core.overlay.ProposalSink;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * What every {@link ProposalSink} does (IMPLEMENTATION §3.1): a valid proposal is queued under an id of its own, and one
 * for a module the overlay does not have is rejected with a reason the agent can act on. Run against
 * {@link InMemoryProposals} and {@code overlay}'s store.
 */
public abstract class ProposalSinkContract {
    /** A sink to test, fresh for each test. */
    protected abstract ProposalSink sink();

    /** The review scope proposals are made in. */
    protected abstract ReviewScope scope();

    /** A proposal of the kind that the sink queues: for a known module, valid in every way the sink checks. */
    protected abstract OverlayProposal valid(ProposalKind kind);

    /** A module name the overlay does not have. */
    protected String unknownModule() {
        return "no/such/module";
    }

    @Test
    void aValidLearnProposalIsQueuedWithAnId() {
        ProposalResult result = sink().propose(scope(), valid(ProposalKind.LEARN));

        assertThat(result)
                .isInstanceOfSatisfying(
                        ProposalResult.Queued.class, q -> assertThat(q.id()).isNotBlank());
    }

    @Test
    void aValidFindingIsQueuedWithAnId() {
        ProposalResult result = sink().propose(scope(), valid(ProposalKind.FINDING));

        assertThat(result)
                .isInstanceOfSatisfying(
                        ProposalResult.Queued.class, q -> assertThat(q.id()).isNotBlank());
    }

    @Test
    void twoProposalsGetTwoIds() {
        ProposalSink sink = sink();

        ProposalResult a = sink.propose(scope(), valid(ProposalKind.LEARN));
        ProposalResult b = sink.propose(scope(), valid(ProposalKind.FLAG));

        assertThat(a).isInstanceOf(ProposalResult.Queued.class);
        assertThat(b).isInstanceOf(ProposalResult.Queued.class);
        assertThat(((ProposalResult.Queued) a).id()).isNotEqualTo(((ProposalResult.Queued) b).id());
    }

    @Test
    void aProposalForAnUnknownModuleIsRejectedWithAReason() {
        OverlayProposal known = valid(ProposalKind.LEARN);
        String payload = known.payloadJson().replace("\"" + known.module() + "\"", "\"" + unknownModule() + "\"");
        OverlayProposal unknown =
                new OverlayProposal(Optional.of(scope().job()), ProposalKind.LEARN, unknownModule(), payload);

        ProposalResult result = sink().propose(scope(), unknown);

        assertThat(result)
                .isInstanceOfSatisfying(
                        ProposalResult.Rejected.class,
                        r -> assertThat(r.reasons())
                                .isNotEmpty()
                                .allSatisfy(reason -> assertThat(reason).isNotBlank())
                                .anySatisfy(reason -> assertThat(reason).contains(unknownModule())));
    }
}
