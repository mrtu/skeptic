package dev.joao.skeptic.overlay.internal.propose;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.overlay.ProposalResult;
import dev.joao.skeptic.overlay.propose.FindingOutStatus;
import dev.joao.skeptic.overlay.propose.ProposalChange;
import dev.joao.skeptic.overlay.propose.ProposalContext;
import dev.joao.skeptic.overlay.propose.ProposalLimits;
import dev.joao.skeptic.overlay.propose.ProposalStatus;
import dev.joao.skeptic.overlay.propose.Proposals;
import dev.joao.skeptic.overlay.propose.QueuedFinding;
import dev.joao.skeptic.overlay.propose.StoredProposal;
import dev.joao.skeptic.overlay.propose.Validation;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The proposal store: what is stored, the status rules, re-validation, and the per-job finding queue. */
class SqliteProposalsTest {
    @TempDir
    Path tempDir;

    private ProposalWorld world;
    private Proposals proposals;

    @BeforeEach
    void setUp() {
        world = new ProposalWorld(tempDir);
        proposals = world.proposals();
    }

    @AfterEach
    void tearDown() {
        world.close();
    }

    private static final String LEARN =
            LearnValidatorTest.learn("how is an order charged?", ProposalWorld.SERVICE_FILE);
    private static final String DUPLICATE_FLOW =
            FlowValidatorTest.SAVE_FLOW.replace("how is an order stored?", "how is an order paid?");

    private String queued(ProposalResult result) {
        assertThat(result).isInstanceOf(ProposalResult.Queued.class);
        return ((ProposalResult.Queued) result).id();
    }

    private String submit(ProposalKind kind, String module, String payload) {
        return queued(proposals.submit(world.context(), world.proposal(kind, module, payload)));
    }

    private static StoredProposal changed(ProposalChange change) {
        assertThat(change).isInstanceOf(ProposalChange.Changed.class);
        return ((ProposalChange.Changed) change).proposal();
    }

    private static ProposalChange.Refused refused(ProposalChange change) {
        assertThat(change).isInstanceOf(ProposalChange.Refused.class);
        return (ProposalChange.Refused) change;
    }

    // --- learn, flow and flag proposals

    @Test
    void aValidProposalIsStoredAsProposedWithItsContextAndValidation() {
        String id = submit(ProposalKind.LEARN, "svc", LEARN);

        StoredProposal stored = proposals.get(id).orElseThrow();

        assertThat(stored.status()).isEqualTo(ProposalStatus.PROPOSED);
        assertThat(stored.kind()).isEqualTo(ProposalKind.LEARN);
        assertThat(stored.module()).isEqualTo("svc");
        assertThat(stored.payloadJson()).isEqualTo(LEARN);
        assertThat(stored.context()).isEqualTo(world.context());
        assertThat(stored.validation().ok()).isTrue();
        assertThat(stored.validation().checkedAt()).contains(world.overlay);
        assertThat(stored.replace()).isFalse();
        assertThat(stored.createdAt()).isEqualTo(world.clock.instant());
        assertThat(stored.decidedAt()).isEmpty();
        assertThat(proposals.list(ProposalStatus.PROPOSED))
                .extracting(StoredProposal::id)
                .containsExactly(id);
        assertThat(proposals.forPr(PrNumber.of(7)))
                .extracting(StoredProposal::id)
                .containsExactly(id);
        assertThat(proposals.forPr(PrNumber.of(8))).isEmpty();
    }

    @Test
    void aProposalThatBreaksARuleIsRejectedAndNotStored() {
        ProposalResult result = proposals.submit(
                world.context(),
                world.proposal(ProposalKind.LEARN, "svc", LearnValidatorTest.learn("q?", "svc/New.java")));

        assertThat(result)
                .isInstanceOfSatisfying(
                        ProposalResult.Rejected.class,
                        r -> assertThat(r.reasons())
                                .singleElement()
                                .asString()
                                .contains("does not exist at the overlay commit"));
        assertThat(proposals.list(ProposalStatus.PROPOSED)).isEmpty();
    }

    @Test
    void aProposalWhoseJobIsNotItsContextsIsRejected() {
        OverlayProposal other = new OverlayProposal(Optional.empty(), ProposalKind.LEARN, "svc", LEARN);

        assertThat(proposals.submit(world.context(), other)).isInstanceOf(ProposalResult.Rejected.class);
    }

    @Test
    void approveNeedsAnOkValidation() {
        String id = submit(ProposalKind.LEARN, "svc", LEARN);
        world.clock.advance(Duration.ofMinutes(1));

        StoredProposal approved = changed(proposals.approve(id));

        assertThat(approved.status()).isEqualTo(ProposalStatus.APPROVED);
        assertThat(approved.decidedAt()).contains(world.clock.instant());
        assertThat(proposals.list(ProposalStatus.APPROVED))
                .extracting(StoredProposal::id)
                .containsExactly(id);
    }

    @Test
    void aDuplicateQuestionFlowIsRejectedAndAcceptedOnlyAfterReplace() {
        String id = submit(ProposalKind.FLOW, "web", DUPLICATE_FLOW);
        StoredProposal stored = proposals.get(id).orElseThrow();
        assertThat(stored.validation().outcome()).isEqualTo(Validation.Outcome.FAILED);
        assertThat(stored.validation().conflicts()).hasSize(1);

        ProposalChange.Refused first = refused(proposals.approve(id));
        assertThat(first.reason()).contains("failed");
        assertThat(first.proposal().status()).isEqualTo(ProposalStatus.PROPOSED);

        StoredProposal replaced = changed(proposals.replace(id));
        assertThat(replaced.replace()).isTrue();
        assertThat(replaced.validation().conflicts())
                .singleElement()
                .satisfies(c -> assertThat(c.replaced()).isTrue());

        assertThat(changed(proposals.approve(id)).status()).isEqualTo(ProposalStatus.APPROVED);
    }

    @Test
    void replaceIsRefusedWhenNothingConflicts() {
        String id = submit(ProposalKind.LEARN, "svc", LEARN);

        assertThat(refused(proposals.replace(id)).reason()).contains("nothing to replace");
        assertThat(proposals.get(id).orElseThrow().replace()).isFalse();
    }

    @Test
    void anEditValidatesAgainClearsReplaceAndSendsAnApprovedProposalBack() {
        String id = submit(ProposalKind.FLOW, "web", DUPLICATE_FLOW);
        changed(proposals.replace(id));
        changed(proposals.approve(id));

        StoredProposal edited = changed(proposals.edit(id, DUPLICATE_FLOW.replace("Save an order", "Store an order")));

        assertThat(edited.status()).isEqualTo(ProposalStatus.PROPOSED);
        assertThat(edited.replace()).isFalse();
        assertThat(edited.payloadJson()).contains("Store an order");
        assertThat(edited.validation().ok()).isFalse();
        assertThat(refused(proposals.approve(id)).reason()).contains("failed");
    }

    @Test
    void anEditThatBreaksARuleIsStoredSoTheUserSeesWhy() {
        String id = submit(ProposalKind.LEARN, "svc", LEARN);

        StoredProposal edited = changed(proposals.edit(id, LearnValidatorTest.learn("q?", "svc/New.java")));

        assertThat(edited.validation().problems()).singleElement().asString().contains("does not exist");
        assertThat(refused(proposals.approve(id)).proposal().status()).isEqualTo(ProposalStatus.PROPOSED);
    }

    @Test
    void approveValidatesAgainSoAProposalThatNoLongerHoldsIsRefused() {
        String id = submit(ProposalKind.LEARN, "svc", LEARN);
        world.head.set(Optional.of(CommitSha.of("1".repeat(40))));

        ProposalChange.Refused refusal = refused(proposals.approve(id));

        assertThat(refusal.proposal().validation().notRun())
                .singleElement()
                .asString()
                .contains("not in Skeptic's clone");
        assertThat(refusal.proposal().status()).isEqualTo(ProposalStatus.PROPOSED);
    }

    @Test
    void symbolChecksThatDidNotRunRunAgainOnApprove() {
        try (ProposalWorld bare = new ProposalWorld(tempDir.resolve("bare"), false)) {
            Proposals store = bare.proposals();
            String id = queued(
                    store.submit(bare.context(), bare.proposal(ProposalKind.FLOW, "web", FlowValidatorTest.SAVE_FLOW)));
            assertThat(store.get(id).orElseThrow().validation().outcome()).isEqualTo(Validation.Outcome.INCOMPLETE);
            assertThat(refused(store.approve(id)).reason()).contains("incomplete");

            bare.index();

            StoredProposal approved = changed(store.approve(id));
            assertThat(approved.status()).isEqualTo(ProposalStatus.APPROVED);
            assertThat(approved.validation().normalized()).isPresent();
        }
    }

    @Test
    void rejectIsFinal() {
        String id = submit(ProposalKind.LEARN, "svc", LEARN);

        assertThat(changed(proposals.reject(id)).status()).isEqualTo(ProposalStatus.REJECTED);
        assertThat(refused(proposals.approve(id)).reason()).contains("it is rejected");
        assertThat(refused(proposals.edit(id, LEARN)).reason()).contains("it is rejected");
        assertThat(refused(proposals.reject(id)).reason()).contains("it is rejected");
    }

    @Test
    void anApprovedProposalCanBeRejected() {
        String id = submit(ProposalKind.LEARN, "svc", LEARN);
        changed(proposals.approve(id));

        assertThat(changed(proposals.reject(id)).status()).isEqualTo(ProposalStatus.REJECTED);
    }

    @Test
    void onlyAnApprovedProposalIsMarkedAppliedWithItsCommit() {
        String id = submit(ProposalKind.LEARN, "svc", LEARN);
        CommitSha commit = CommitSha.of("a".repeat(40));

        assertThat(refused(proposals.markApplied(id, Optional.of(commit))).reason())
                .contains("only an approved");
        changed(proposals.approve(id));
        StoredProposal applied = changed(proposals.markApplied(id, Optional.of(commit)));

        assertThat(applied.status()).isEqualTo(ProposalStatus.APPLIED);
        assertThat(applied.appliedCommit()).contains(commit);
        assertThat(refused(proposals.reject(id)).reason()).contains("it is applied");
        assertThat(refused(proposals.markApplied(id, Optional.empty())).reason())
                .contains("only an approved");
    }

    @Test
    void anUnknownIdIsNotFound() {
        assertThat(proposals.get("nope")).isEmpty();
        assertThat(proposals.approve("nope")).isEqualTo(new ProposalChange.NotFound("nope"));
        assertThat(proposals.reject("nope")).isEqualTo(new ProposalChange.NotFound("nope"));
        assertThat(proposals.edit("nope", LEARN)).isEqualTo(new ProposalChange.NotFound("nope"));
        assertThat(proposals.replace("nope")).isEqualTo(new ProposalChange.NotFound("nope"));
        assertThat(proposals.markApplied("nope", Optional.empty())).isEqualTo(new ProposalChange.NotFound("nope"));
    }

    @Test
    void aChangeMadeWhileValidatingIsNotOverwritten() {
        String id = submit(ProposalKind.LEARN, "svc", LEARN);
        Optional<CommitSha> overlay = Optional.of(world.overlay);
        boolean[] once = {false};
        // The checkout head is read when validation starts: the user rejects it from another tab meanwhile
        Proposals store = new SqliteProposals(
                databaseOf(),
                new ProposalValidator(new dev.joao.skeptic.overlay.propose.ProposalSources(
                        world.reader, world.checkout, world.git, world.git, world.facts, () -> {
                            if (!once[0]) {
                                once[0] = true;
                                proposals.reject(id);
                            }
                            return overlay;
                        })),
                ProposalLimits.DEFAULT,
                world.clock,
                new dev.joao.skeptic.core.id.UlidGenerator(world.clock));

        ProposalChange.Refused refusal = refused(store.approve(id));

        assertThat(refusal.reason()).contains("changed meanwhile");
        assertThat(proposals.get(id).orElseThrow().status()).isEqualTo(ProposalStatus.REJECTED);
    }

    private javax.sql.DataSource databaseOf() {
        return world.dataSource();
    }

    // --- findings

    private String finding(int baseLine) {
        return FindingValidatorTest.finding("Defect " + baseLine + ".", ProposalWorld.SERVICE_FILE, baseLine, "BASE");
    }

    @Test
    void aValidFindingIsQueuedForItsJob() {
        String id = submit(ProposalKind.FINDING, "svc", finding(6));

        List<QueuedFinding> queued = proposals.queuedFindings(world.job);

        assertThat(queued).singleElement().satisfies(f -> {
            assertThat(f.id()).isEqualTo(id);
            assertThat(f.status()).isEqualTo(FindingOutStatus.QUEUED);
            assertThat(f.validation().ok()).isTrue();
            assertThat(f.module()).isEqualTo("svc");
        });
        assertThat(proposals.list(ProposalStatus.PROPOSED)).isEmpty();
        assertThat(proposals.queuedFindings(JobId.of("01JD0000000000000000000001")))
                .isEmpty();
    }

    @Test
    void aFindingThatBreaksARuleIsRejectedAndNotQueued() {
        ProposalResult result =
                proposals.submit(world.context(), world.proposal(ProposalKind.FINDING, "svc", finding(10)));

        assertThat(result)
                .isInstanceOfSatisfying(
                        ProposalResult.Rejected.class,
                        r -> assertThat(r.reasons()).singleElement().asString().contains("F-abc123"));
        assertThat(proposals.queuedFindings(world.job)).isEmpty();
    }

    @Test
    void aFindingNeedsAJob() {
        OverlayProposal proposal = new OverlayProposal(Optional.empty(), ProposalKind.FINDING, "svc", finding(6));

        assertThat(proposals.submit(world.userContext(), proposal))
                .isInstanceOfSatisfying(
                        ProposalResult.Rejected.class,
                        r -> assertThat(r.reasons()).singleElement().asString().contains("review job"));
    }

    @Test
    void aJobQueuesAtMostTheCapOfFindings() {
        Proposals capped = world.proposals(
                new ProposalLimits(1, 300, 10, 500, 500, 10, 200, 300, 200, 30, 2_000, 1_000, 4L << 20, 8, 5_000));
        queued(capped.submit(world.context(), world.proposal(ProposalKind.FINDING, "svc", finding(6))));

        ProposalResult second = capped.submit(
                world.context(),
                world.proposal(
                        ProposalKind.FINDING,
                        "svc",
                        FindingValidatorTest.finding("Other.", "svc/JdbcOrderDao.java", 4, "BASE")));

        assertThat(second)
                .isInstanceOfSatisfying(
                        ProposalResult.Rejected.class,
                        r -> assertThat(r.reasons())
                                .singleElement()
                                .asString()
                                .contains("already reported 1 overlay findings"));
        assertThat(ProposalLimits.DEFAULT.findingsPerJob()).isEqualTo(10);
    }

    @Test
    void aSkippedFindingDoesNotCountTowardsTheCap() {
        Proposals capped = world.proposals(
                new ProposalLimits(1, 300, 10, 500, 500, 10, 200, 300, 200, 30, 2_000, 1_000, 4L << 20, 8, 5_000));
        String first = queued(capped.submit(world.context(), world.proposal(ProposalKind.FINDING, "svc", finding(6))));
        assertThat(capped.markSkipped(first)).isTrue();

        assertThat(capped.submit(world.context(), world.proposal(ProposalKind.FINDING, "svc", finding(6))))
                .isInstanceOf(ProposalResult.Queued.class);
    }

    @Test
    void aSecondFindingOfTheJobOnTheSameSymbolIsRejected() {
        submit(ProposalKind.FINDING, "svc", finding(6));

        ProposalResult again = proposals.submit(
                world.context(),
                world.proposal(ProposalKind.FINDING, "svc", finding(5).replace("Defect 5.", "Another view.")));

        assertThat(again)
                .isInstanceOfSatisfying(
                        ProposalResult.Rejected.class,
                        r -> assertThat(r.reasons()).singleElement().asString().contains("this job already reported"));
    }

    @Test
    void withoutAnIndexASecondFindingOfTheJobWithTheSameEvidenceIsRejected() {
        try (ProposalWorld bare = new ProposalWorld(tempDir.resolve("bare"), false)) {
            Proposals store = bare.proposals();
            queued(store.submit(bare.context(), bare.proposal(ProposalKind.FINDING, "svc", finding(6))));

            ProposalResult same = store.submit(
                    bare.context(),
                    bare.proposal(ProposalKind.FINDING, "svc", finding(6).replace("Defect 6.", "Reworded.")));
            ProposalResult other = store.submit(bare.context(), bare.proposal(ProposalKind.FINDING, "svc", finding(5)));

            assertThat(same).isInstanceOf(ProposalResult.Rejected.class);
            assertThat(other).isInstanceOf(ProposalResult.Queued.class);
        }
    }

    @Test
    void anotherJobMayReportTheSameCode() {
        submit(ProposalKind.FINDING, "svc", finding(6));
        JobId other = JobId.of("01JD0000000000000000000001");
        ProposalContext context = new ProposalContext(Optional.of(other), PrNumber.of(7), world.base, world.prHead);

        ProposalResult result = proposals.submit(
                context, new OverlayProposal(Optional.of(other), ProposalKind.FINDING, "svc", finding(6)));

        assertThat(result).isInstanceOf(ProposalResult.Queued.class);
    }

    @Test
    void queuedFindingsAreValidatedAgain() {
        submit(ProposalKind.FINDING, "svc", finding(6));
        world.head.set(Optional.empty());

        assertThat(proposals.queuedFindings(world.job))
                .singleElement()
                .satisfies(f -> assertThat(f.validation().outcome()).isEqualTo(Validation.Outcome.INCOMPLETE));
    }

    @Test
    void importedAndSkippedFindingsLeaveTheQueue() {
        String a = submit(ProposalKind.FINDING, "svc", finding(6));
        String b = submit(
                ProposalKind.FINDING,
                "svc",
                FindingValidatorTest.finding("Other.", "svc/JdbcOrderDao.java", 4, "BASE"));

        assertThat(proposals.markImported(a, Optional.of("F-123456"))).isTrue();
        assertThat(proposals.markSkipped(b)).isTrue();

        assertThat(proposals.queuedFindings(world.job)).isEmpty();
        assertThat(proposals.markImported(a, Optional.empty())).isFalse();
        assertThat(proposals.markSkipped(a)).isFalse();
        assertThat(proposals.markImported("nope", Optional.empty())).isFalse();
    }
}
