package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.overlay.ProposalSink;
import dev.joao.skeptic.core.testing.InMemoryProposals;
import dev.joao.skeptic.core.testing.ProposalSinkContract;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.io.TempDir;

/** {@link ProposalSinkContract} on the fake and on the real store. */
class ProposalSinkContractTest {
    static OverlayProposal valid(ProposalWorld world, ProposalKind kind) {
        return switch (kind) {
            case LEARN ->
                world.proposal(kind, "svc", LearnValidatorTest.learn("how is an order charged?", "svc/OrderDao.java"));
            case FLAG ->
                world.proposal(kind, "svc", FlagValidatorTest.flag(ProposalWorld.SAVE, "Writes, OrderService.java:4"));
            case FLOW -> world.proposal(kind, "web", FlowValidatorTest.SAVE_FLOW);
            case FINDING ->
                world.proposal(
                        kind, "svc", FindingValidatorTest.finding("Saves.", ProposalWorld.SERVICE_FILE, 6, "BASE"));
        };
    }

    static ReviewScope scope(ProposalWorld world) {
        return new ReviewScope(world.job, world.context().pr(), world.base, world.prHead, Set.of());
    }

    @Nested
    class Real extends ProposalSinkContract {
        @TempDir
        Path tempDir;

        private ProposalWorld world;

        @BeforeEach
        void setUp() {
            world = new ProposalWorld(tempDir);
        }

        @AfterEach
        void tearDown() {
            world.close();
        }

        @Override
        protected ProposalSink sink() {
            return world.proposals();
        }

        @Override
        protected ReviewScope scope() {
            return ProposalSinkContractTest.scope(world);
        }

        @Override
        protected OverlayProposal valid(ProposalKind kind) {
            return ProposalSinkContractTest.valid(world, kind);
        }
    }

    @Nested
    class Fake extends ProposalSinkContract {
        @TempDir
        Path tempDir;

        private ProposalWorld world;

        @BeforeEach
        void setUp() {
            world = new ProposalWorld(tempDir);
        }

        @AfterEach
        void tearDown() {
            world.close();
        }

        @Override
        protected ProposalSink sink() {
            return new InMemoryProposals(Set.of("svc", "web"));
        }

        @Override
        protected ReviewScope scope() {
            return ProposalSinkContractTest.scope(world);
        }

        @Override
        protected OverlayProposal valid(ProposalKind kind) {
            return ProposalSinkContractTest.valid(world, kind);
        }
    }
}
