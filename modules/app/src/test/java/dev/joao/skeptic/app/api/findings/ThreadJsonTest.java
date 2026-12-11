package dev.joao.skeptic.app.api.findings;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.findings.FindingJson.ClosedEditJson;
import dev.joao.skeptic.app.api.findings.FindingJson.PendingEditJson;
import dev.joao.skeptic.app.api.findings.FindingJson.ReopenAs;
import dev.joao.skeptic.app.api.jobs.OpenApiContract;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.edits.ClosedEdit;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditOrigin;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.EditState;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.export.ReopenProbe;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The THR kinds and fields in the contract's {@code PendingEdit} and {@code ClosedEdit} (THR-2's request), and the
 * activity cursor's order (THR-5).
 */
class ThreadJsonTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final OpenApiContract CONTRACT = OpenApiContract.get();
    private static final CommitSha HEAD = CommitSha.of("3333333333333333333333333333333333333333");
    private static final Anchor PRIMARY = anchor(AnchorRole.PRIMARY);

    private static Anchor anchor(AnchorRole role) {
        return new Anchor(HEAD, RepoPath.of("Svc.java"), Side.HEAD, LineRange.of(3, 4), "a".repeat(64), role, false);
    }

    private static PendingEdit proposed(EditPayload payload) {
        return new PendingEdit(
                EditId.of("01JF0000000000000000000ED1"),
                PrNumber.of(301),
                FindingKey.of("01JF0000000000000000000F01"),
                payload,
                "agent",
                Instant.parse("2026-12-11T10:00:00Z"),
                EditOrigin.AGENT_PROPOSAL,
                Optional.of(new PendingEdit.Proposed(
                        JobId.of("01JF0000000000000000000J01"), Optional.of("01JF0000000000000000000M01"), "Why.")));
    }

    private static void valid(String schema, Object value) {
        assertThat(CONTRACT.validateSchema(schema, JSON.writeValueAsString(value)))
                .isEmpty();
    }

    @Test
    void anAnchorEditCarriesItsNewAnchorAndEvidenceItsRelatedAnchors() {
        Map<String, Object> moved =
                PendingEditJson.payload(EditPayload.Text.reanchor("`Svc.java:3-4`", PRIMARY), ReopenAs.SAME_ID);
        assertThat(moved).containsKeys("where", "anchor").doesNotContainKey("anchors");
        assertThat(JSON.valueToTree(moved).get("anchor").get("lines").get("end").asInt())
                .isEqualTo(4);

        EditPayload.Text evidence = new EditPayload.Text(
                Optional.empty(),
                Optional.empty(),
                Optional.of("Also read by OrgFilter"),
                Optional.empty(),
                Optional.empty(),
                List.of(anchor(AnchorRole.RELATED)));
        Map<String, Object> related = PendingEditJson.payload(evidence, ReopenAs.SAME_ID);
        assertThat(related).containsKeys("what", "anchors").doesNotContainKey("anchor");

        PendingEditJson json =
                PendingEditJson.of(proposed(EditPayload.Text.reanchor("`Svc.java:3`", PRIMARY)), ReopenAs.SAME_ID);
        assertThat(json.kind()).isEqualTo("anchor");
        assertThat(json.origin()).isEqualTo(EditOrigin.AGENT_PROPOSAL);
        assertThat(json.rationale()).contains("Why.");
        assertThat(json.message()).contains("01JF0000000000000000000M01");
        assertThat(json.proposedBy()).contains("01JF0000000000000000000J01");
        valid("PendingEdit", json);
    }

    @Test
    void aReopenSaysHowItWouldBeExported() {
        EditPayload.Accept reopen = EditPayload.Accept.reopen(
                new FindingText("Cache", "`Svc.java:3`", "Grows.", Optional.of("Heap."), "Bounded"), "Still grows");
        assertThat(PendingEditJson.payload(reopen, ReopenAs.NEW_ID))
                .containsEntry("reason", "Still grows")
                .containsEntry("reopenAs", "NEW_ID");
        assertThat(PendingEditJson.payload(new EditPayload.Accept(reopen.text()), ReopenAs.NEW_ID))
                .doesNotContainKeys("reason", "reopenAs");
        assertThat(ReopenAs.of(ReopenProbe.accepting())).isEqualTo(ReopenAs.SAME_ID);
        assertThat(ReopenAs.of(ReopenProbe.refusing())).isEqualTo(ReopenAs.NEW_ID);
        valid("PendingEdit", PendingEditJson.of(proposed(reopen), ReopenAs.NEW_ID));
    }

    @Test
    void aRejectedProposalKeepsTheUsersReason() {
        ClosedEditJson json = ClosedEditJson.of(
                new ClosedEdit(
                        proposed(new EditPayload.VoidFinding("Guarded")),
                        EditState.REJECTED,
                        "user",
                        Instant.parse("2026-12-11T10:05:00Z"),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.of("<b>No</b>")),
                ReopenAs.SAME_ID);
        assertThat(json.rejectReason()).contains("<b>No</b>");
        assertThat(json.state()).isEqualTo(EditState.REJECTED);
        assertThat(json.origin()).isEqualTo(EditOrigin.AGENT_PROPOSAL);
        valid("ClosedEdit", json);
    }

    @Test
    void theActivityCursorOrdersByTimeThenRunsBeforeEventsThenId() {
        ActivityCursor event = new ActivityCursor(1_000, false, "01JF0000000000000000000E05");
        assertThat(event.before(999, true, "zzz")).isTrue();
        assertThat(event.before(1_001, false, "00")).isFalse();
        assertThat(event.before(1_000, true, "x"))
                .as("a run of the same millisecond came first")
                .isFalse();
        assertThat(event.before(1_000, false, "01JF0000000000000000000E04")).isTrue();
        assertThat(event.before(1_000, false, "01JF0000000000000000000E06")).isFalse();
        ActivityCursor run = new ActivityCursor(1_000, true, "b");
        assertThat(run.before(1_000, false, "anything")).isTrue();
        assertThat(run.before(1_000, true, "a")).isTrue();
        assertThat(run.before(1_000, true, "c")).isFalse();

        assertThat(ActivityCursor.parse(event.format())).isEqualTo(event);
        assertThat(event.eventsBefore()).contains(event.id());
        // Every event of the run's millisecond is below the floor of the next one
        String floor = run.eventsBefore().orElseThrow();
        assertThat(floor).hasSize(26);
        assertThat(dev.joao.skeptic.core.id.Ulid.timestamp(floor).toEpochMilli())
                .isEqualTo(1_001);
        assertThat(ActivityCursor.ulidFloor(0)).isEqualTo("0".repeat(26));
    }
}
