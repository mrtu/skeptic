package dev.joao.skeptic.mcp.ask;

import static dev.joao.skeptic.mcp.ask.AskFixture.errors;
import static dev.joao.skeptic.mcp.ask.AskFixture.status;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.finding.ProposalSubmission;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

/**
 * The six {@code propose_*} tools against {@code InMemoryAskSink}: each happy path stores exactly the proposal the
 * agent made for the scope's finding, anchors are checked as {@code submit_finding} checks them, and every refusal is
 * a successful call with {@code status: "rejected"} and a fix-it message, never a stored proposal.
 */
class AskProposalToolsTest {
    private final AskFixture f = new AskFixture();

    private ProposalSubmission onlyProposal() {
        List<dev.joao.skeptic.core.testing.InMemoryAskSink.Stored> stored = f.sink.proposals(f.scope.job());
        assertThat(stored).hasSize(1);
        assertThat(stored.getFirst().scope()).isEqualTo(f.scope);
        return stored.getFirst().proposal();
    }

    private void accepted(ToolResult result) {
        assertThat(result.isSuccess()).as(result.toString()).isTrue();
        assertThat(status(result)).as(result.toString()).isEqualTo("accepted");
        assertThat(result.data().orElseThrow().path("id").asString()).isNotBlank();
    }

    private List<String> rejected(ToolResult result) {
        assertThat(result.isSuccess()).as(result.toString()).isTrue();
        assertThat(status(result)).as(result.toString()).isEqualTo("rejected");
        return errors(result);
    }

    @Test
    void proposeTextStoresTheFieldsGiven() {
        ObjectNode args = f.text("title", "Missing org scope on save");
        ((ObjectNode) args.path("fields")).put("rule", "Every write is scoped to the org");

        accepted(f.call("propose_text", args));

        assertThat(onlyProposal())
                .isEqualTo(new ProposalSubmission.Text(
                        Map.of(
                                ProposalSubmission.Field.TITLE, "Missing org scope on save",
                                ProposalSubmission.Field.RULE, "Every write is scoped to the org"),
                        "The title should name the field."));
    }

    @Test
    void proposeTextWithNoFieldIsAValidationError() {
        ObjectNode args = f.mapper.createObjectNode().put("rationale", "r");
        args.putObject("fields");

        ToolResult result = f.call("propose_text", args);

        assertThat(result.error().orElseThrow().code()).isEqualTo("validation_error");
        assertThat(f.sink.proposals(f.scope.job())).isEmpty();
    }

    @Test
    void proposeSeverityStoresTheSeverity() {
        accepted(f.call("propose_severity", f.severity("nit")));

        assertThat(onlyProposal())
                .isEqualTo(new ProposalSubmission.SeverityChange(Severity.NIT, "The filter guarantees the org."));
    }

    @Test
    void eachSeverityNameMapsToItsSeverity() {
        for (var entry : Map.of(
                        "blocker", Severity.BLOCKER,
                        "warning", Severity.WARNING,
                        "suggestion", Severity.SUGGESTION)
                .entrySet()) {
            AskFixture fresh = new AskFixture();
            accepted(fresh.call("propose_severity", fresh.severity(entry.getKey())));
            assertThat(((ProposalSubmission.SeverityChange) fresh.sink
                                    .proposals(fresh.scope.job())
                                    .getFirst()
                                    .proposal())
                            .to())
                    .isEqualTo(entry.getValue());
        }
    }

    @Test
    void proposeEvidenceStoresRelatedAnchorsCheckedAtTheirSide() {
        ObjectNode args = f.evidence(
                f.anchor("HEAD", "src/Svc.java", 3, 3, "  long b;"),
                f.anchor("BASE", "src/Svc.java", 3, 3, "  int b;"));
        args.put("what", "The field widens to long");

        accepted(f.call("propose_evidence", args));

        assertThat(onlyProposal())
                .isEqualTo(new ProposalSubmission.Evidence(
                        List.of(
                                new AnchorInput(
                                        Side.HEAD,
                                        RepoPath.of("src/Svc.java"),
                                        LineRange.line(3),
                                        "  long b;",
                                        AnchorRole.RELATED),
                                new AnchorInput(
                                        Side.BASE,
                                        RepoPath.of("src/Svc.java"),
                                        LineRange.line(3),
                                        "  int b;",
                                        AnchorRole.RELATED)),
                        Optional.of("The field widens to long"),
                        Optional.empty(),
                        "Svc is the only caller of save."));
    }

    @Test
    void proposeAnchorStoresAPrimaryAnchorAndItsWhere() {
        accepted(f.call("propose_anchor", f.reanchor(f.anchor("HEAD", "src/Svc.java", 2, 3, "  int a;\n  long b;"))));

        assertThat(onlyProposal())
                .isEqualTo(new ProposalSubmission.Reanchor(
                        new AnchorInput(
                                Side.HEAD,
                                RepoPath.of("src/Svc.java"),
                                LineRange.of(2, 3),
                                "  int a;\n  long b;",
                                AnchorRole.PRIMARY),
                        "`src/Svc.java:3` `long b`",
                        "The defect is the widening on line 3."));
    }

    @Test
    void proposeVoidStoresTheReason() {
        accepted(f.call("propose_void", f.voiding()));

        assertThat(onlyProposal())
                .isEqualTo(new ProposalSubmission.VoidFinding(
                        "OrgFilter rejects requests without an org", "OrgFilter.java:41 checks it first."));
    }

    @Test
    void proposeReopenOnAClosedFinding() {
        f.sink.closed(AskFixture.FINDING);

        accepted(f.call("propose_reopen", f.reopen()));

        assertThat(onlyProposal()).isEqualTo(new ProposalSubmission.Reopen("The fix was reverted at head."));
    }

    @Test
    void theSinksRefusalsComeBackAsRejectedWithItsText() {
        // Reopen of an open finding
        assertThat(rejected(f.call("propose_reopen", f.reopen())))
                .containsExactly("the finding is open: only a closed finding can be reopened");
        // A field marker, and an id of another PR
        assertThat(rejected(f.call("propose_text", f.text("what", "**Status:** fixed"))))
                .containsExactly("what has a field marker such as **Status:**: write the text only");
        assertThat(rejected(f.call("propose_text", f.text("rule", "Same as 18163-W1"))))
                .containsExactly("rule names 18163-W1, a finding of another PR");
        // A blank rationale passes the schema's minimum length and is refused by the sink
        assertThat(rejected(f.call("propose_severity", f.severity("nit").put("rationale", "   "))))
                .containsExactly("rationale is blank: say why the finding should change");
        assertThat(f.sink.proposals(f.scope.job())).isEmpty();
    }

    @Test
    void voidOfAClosedFindingIsRefused() {
        f.sink.closed(AskFixture.FINDING);

        assertThat(rejected(f.call("propose_void", f.voiding())))
                .containsExactly("the finding is closed already: nothing to void");
    }

    @Test
    void aSecondProposalOfAKindIsRefused() {
        accepted(f.call("propose_severity", f.severity("nit")));

        assertThat(rejected(f.call("propose_severity", f.severity("blocker"))))
                .containsExactly("this reply has a propose_severity proposal already, one of each kind");
    }

    @Test
    void aSixthProposalIsRefusedWithTheSinksText() {
        accepted(f.call("propose_text", f.text("title", "Missing org scope")));
        accepted(f.call("propose_severity", f.severity("nit")));
        accepted(f.call("propose_evidence", f.evidence(f.anchor("HEAD", "src/Svc.java", 1, 1, "class Svc {"))));
        accepted(f.call("propose_anchor", f.reanchor(f.anchor("HEAD", "src/Svc.java", 3, 3, "  long b;"))));
        accepted(f.call("propose_void", f.voiding()));
        assertThat(f.sink.proposals(f.scope.job())).hasSize(AskSink.MAX_PROPOSALS_PER_JOB);

        List<String> errors = rejected(f.call("propose_reopen", f.reopen()));

        assertThat(errors).contains("this reply has 5 proposals already, the most one reply may make");
        assertThat(f.sink.kinds(f.scope.job()))
                .containsExactly(
                        ProposalKind.TEXT,
                        ProposalKind.SEVERITY,
                        ProposalKind.EVIDENCE,
                        ProposalKind.ANCHOR,
                        ProposalKind.VOID);
    }

    @Test
    void anAnchorOnAFileOnlyAtACommitOutsideTheScopeIsRefused() {
        List<String> errors = rejected(
                f.call("propose_evidence", f.evidence(f.anchor("HEAD", "src/Secret.java", 1, 1, "class Secret {}"))));

        assertThat(errors)
                .containsExactly("anchor 1: \"src/Secret.java\" does not exist at HEAD. Check the path with the source"
                        + " or grep tool");
        assertThat(f.sink.proposals(f.scope.job())).isEmpty();
    }

    @Test
    void anAnchorReadsItsSidesCommitOnly() {
        // "int b" is line 3 at the merge-base, not at the head the scope pinned
        List<String> errors =
                rejected(f.call("propose_anchor", f.reanchor(f.anchor("HEAD", "src/Svc.java", 3, 3, "  int b;"))));

        assertThat(errors).singleElement().asString().contains("reads \"  long b;\", not \"  int b;\"");
        assertThat(f.sink.proposals(f.scope.job())).isEmpty();
    }

    @Test
    void aBinaryFileCannotBeAnchored() {
        List<String> errors =
                rejected(f.call("propose_evidence", f.evidence(f.anchor("HEAD", "bin/blob.bin", 1, 1, "a"))));

        assertThat(errors)
                .containsExactly("anchor 1: \"bin/blob.bin\" at HEAD is a binary file. Anchor lines of a text file");
    }

    @Test
    void aFileOverTwoMebibytesCannotBeAnchored() {
        List<String> errors =
                rejected(f.call("propose_anchor", f.reanchor(f.anchor("BASE", "gen/Huge.txt", 1, 1, "x"))));

        assertThat(errors).singleElement().asString().contains("over the 2097152 byte limit for anchors");
    }

    @Test
    void oneBadAnchorRefusesTheWholeEvidence() {
        List<String> errors = rejected(f.call(
                "propose_evidence",
                f.evidence(
                        f.anchor("HEAD", "src/Svc.java", 1, 1, "class Svc {"),
                        f.anchor("HEAD", "src/Svc.java", 99, 99, "nothing"))));

        assertThat(errors).singleElement().asString().startsWith("anchor 2: line 99 of \"src/Svc.java\" at HEAD");
        assertThat(f.sink.proposals(f.scope.job())).isEmpty();
    }

    @Test
    void aHostilePathIsQuotedInTheMessage() {
        List<String> errors =
                rejected(f.call("propose_evidence", f.evidence(f.anchor("HEAD", "src/\"evil\"‮.java", 1, 1, "x"))));

        assertThat(errors).singleElement().asString().startsWith("anchor 1: path \"src/\\\"evil\\\"");
    }

    @Test
    void anUnavailableDiffIsAnErrorAndStoresNothing() {
        f.diffFails.set(true);

        ToolResult result = f.call("propose_anchor", f.reanchor(f.anchor("BASE", "src/Svc.java", 3, 3, "  int b;")));

        assertThat(result.error().orElseThrow().code()).isEqualTo("unavailable");
        assertThat(f.sink.proposals(f.scope.job())).isEmpty();
    }

    @Test
    void thePrDiffIsComputedOnceForEveryCallOfTheRegistry() {
        accepted(f.call("propose_evidence", f.evidence(f.anchor("BASE", "src/Svc.java", 3, 3, "  int b;"))));
        accepted(f.call("propose_anchor", f.reanchor(f.anchor("BASE", "src/Svc.java", 1, 1, "class Svc {"))));

        assertThat(f.diffs).hasSize(1);
    }

    @Test
    void theRoleIsTheToolsNotAnArgument() {
        ObjectNode anchor =
                f.anchor("HEAD", "src/Svc.java", 1, 1, "class Svc {").put("role", "primary");

        ToolResult result = f.call("propose_evidence", f.evidence(anchor));

        assertThat(result.error().orElseThrow().code()).isEqualTo("invalid_input");
        assertThat(f.sink.proposals(f.scope.job())).isEmpty();
    }
}
