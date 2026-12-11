package dev.joao.skeptic.findings.internal.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.events.FindingEvents;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** The stored forms of snapshots and refs, the operation rules and the actors, as units. */
class EventJsonTest {
    private static final CommitSha HEAD = CommitSha.of("3333333333333333333333333333333333333333");

    private static FindingSnapshot full() {
        return new FindingSnapshot(
                FindingStatus.OPEN,
                Severity.WARNING,
                FindingFileId.parse("301-W1"),
                FindingOrigin.FILE,
                "Cache is never invalidated",
                Optional.of("`SettingsCache.java:20-28`"),
                Optional.of("Entries stay"),
                Optional.of("Stale values"),
                Optional.of("Correctness"),
                Optional.of(new FindingSnapshot.SnapshotAnchor(
                        HEAD,
                        RepoPath.of("src/SettingsCache.java"),
                        Side.HEAD,
                        LineRange.of(20, 28),
                        Optional.of(AnchorStatus.MOVED))),
                false);
    }

    @Test
    void aSnapshotKeepsEveryFieldThroughItsStoredForm() {
        FindingSnapshot s = full();

        assertThat(SnapshotJson.decode(SnapshotJson.encode(s))).isEqualTo(s);
        FindingSnapshot bare = new FindingSnapshot(
                FindingStatus.DRAFT,
                Severity.NIT,
                Optional.empty(),
                FindingOrigin.HUMAN,
                "t",
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                true);
        assertThat(SnapshotJson.decode(SnapshotJson.encode(bare))).isEqualTo(bare);
    }

    @Test
    void aSnapshotTooLargeIsCutToSixteenKibibytesAndSaysSo() {
        FindingSnapshot s = full();
        String huge = "é".repeat(30_000);
        FindingSnapshot big = new FindingSnapshot(
                s.status(),
                s.severity(),
                s.fileId(),
                s.origin(),
                huge,
                Optional.of(huge),
                Optional.of(huge),
                Optional.of(huge),
                Optional.of(huge),
                s.anchor(),
                false);

        String json = SnapshotJson.encode(big);

        assertThat(json.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(SnapshotJson.MAX_BYTES);
        FindingSnapshot cut = SnapshotJson.decode(json);
        assertThat(cut.truncated()).isTrue();
        assertThat(cut.status()).isEqualTo(FindingStatus.OPEN);
        assertThat(cut.anchor()).isEqualTo(s.anchor());
        assertThat(cut.title()).isNotEmpty();
    }

    @Test
    void refsKeepEveryFieldThroughTheirStoredForm() {
        EventRefs refs = EventRefs.edit(EditId.of("01J00000000000000000000001"))
                .withJob(JobId.of("01J00000000000000000000002"))
                .withMessage("01J00000000000000000000003")
                .withLogEntry("2026-03-03 - re-review @ 3333333333")
                .withRollbackOf("01J00000000000000000000004");

        assertThat(RefsJson.decode(RefsJson.encode(refs))).isEqualTo(refs);
        assertThat(RefsJson.decode(RefsJson.encode(EventRefs.none()))).isEqualTo(EventRefs.none());
    }

    @Test
    void laterRefsWinOverEarlierOnes() {
        EventRefs earlier =
                EventRefs.job(JobId.of("01J00000000000000000000002")).withEdit(EditId.of("01J00000000000000000000001"));
        EventRefs later = EventRefs.edit(EditId.of("01J00000000000000000000009"));

        EventRefs both = earlier.over(later);

        assertThat(both.edit()).contains(EditId.of("01J00000000000000000000009"));
        assertThat(both.job()).contains(JobId.of("01J00000000000000000000002"));
    }

    @Test
    void theOperationOfAFindingFollowsWhatChanged() {
        FindingSnapshot s = full();
        FindingSnapshot moved = new FindingSnapshot(
                s.status(),
                s.severity(),
                s.fileId(),
                s.origin(),
                s.title(),
                s.where(),
                s.what(),
                s.failure(),
                s.rule(),
                Optional.empty(),
                false);
        FindingSnapshot retitled = new FindingSnapshot(
                s.status(),
                s.severity(),
                s.fileId(),
                s.origin(),
                "other",
                s.where(),
                s.what(),
                s.failure(),
                s.rule(),
                Optional.empty(),
                false);
        FindingSnapshot numbered = full();
        FindingSnapshot unnumbered = new FindingSnapshot(
                s.status(),
                s.severity(),
                Optional.empty(),
                s.origin(),
                s.title(),
                s.where(),
                s.what(),
                s.failure(),
                s.rule(),
                s.anchor(),
                false);
        EventSpec merge = EventSpec.of(Actor.system(), EventOperation.MERGED);
        EventSpec carry = EventSpec.of(Actor.system(), EventOperation.CARRIED_FORWARD);
        EventSpec export = EventSpec.of(Actor.system(), EventOperation.EXPORTED);
        EventSpec edit = EventSpec.of(Actor.user("joao"), EventOperation.EDIT_MADE);
        EventSpec raw = EventSpec.of(Actor.unattributed(), EventOperation.CHANGED);

        assertThat(EventScopes.operation(merge, Optional.empty(), Optional.of(s)))
                .isEqualTo(EventOperation.CREATED);
        assertThat(EventScopes.operation(raw, Optional.empty(), Optional.of(s))).isEqualTo(EventOperation.CHANGED);
        assertThat(EventScopes.operation(merge, Optional.of(s), Optional.of(moved)))
                .isEqualTo(EventOperation.REANCHORED);
        assertThat(EventScopes.operation(carry, Optional.of(s), Optional.of(moved)))
                .isEqualTo(EventOperation.REANCHORED);
        assertThat(EventScopes.operation(edit, Optional.of(s), Optional.of(moved)))
                .isEqualTo(EventOperation.EDIT_MADE);
        assertThat(EventScopes.operation(merge, Optional.of(s), Optional.of(retitled)))
                .isEqualTo(EventOperation.MERGED);
        assertThat(EventScopes.operation(merge, Optional.of(s), Optional.of(s))).isEqualTo(EventOperation.MERGED);
        assertThat(EventScopes.operation(export, Optional.of(unnumbered), Optional.of(numbered)))
                .isEqualTo(EventOperation.ID_ASSIGNED);
        assertThat(EventScopes.operation(export, Optional.of(numbered), Optional.of(numbered)))
                .isEqualTo(EventOperation.EXPORTED);
        assertThat(EventScopes.operation(merge, Optional.of(unnumbered), Optional.of(numbered)))
                .isEqualTo(EventOperation.MERGED);
        assertThat(EventScopes.operation(edit, Optional.of(s), Optional.empty()))
                .isEqualTo(EventOperation.EDIT_MADE);
    }

    @Test
    void aRowIsKnownByItsTablesKeyColumnsOrItsId() {
        ObjectMapper json = new ObjectMapper();

        assertThat(EventScopes.identity(
                        "finding_anchor", json.readTree("{\"finding_key\":\"K\",\"position\":2,\"path\":\"a\"}")))
                .isEqualTo(EventScopes.identity(
                        "finding_anchor", json.readTree("{\"finding_key\":\"K\",\"position\":2,\"path\":\"b\"}")))
                .isNotEqualTo(EventScopes.identity(
                        "finding_anchor", json.readTree("{\"finding_key\":\"K\",\"position\":3,\"path\":\"a\"}")));
        assertThat(EventScopes.identity("thread_message", json.readTree("{\"id\":\"M1\",\"text\":\"a\"}")))
                .isEqualTo(EventScopes.identity("thread_message", json.readTree("{\"id\":\"M1\",\"text\":\"b\"}")));
        assertThat(EventScopes.identity("other", json.readTree("{\"a\":1}")))
                .isNotEqualTo(EventScopes.identity("other", json.readTree("{\"a\":2}")));
    }

    @Test
    void anActorNamesWhatItsKindNeeds() {
        assertThat(Actor.user(" joao ").id()).contains("joao");
        assertThat(Actor.reviewJob(JobId.of("01J00000000000000000000002")).kind())
                .isEqualTo(Actor.Kind.REVIEW_JOB);
        assertThat(Actor.askJob(JobId.of("01J00000000000000000000002")).kind()).isEqualTo(Actor.Kind.ASK_JOB);
        assertThatThrownBy(() -> Actor.user(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Actor(Actor.Kind.EXPORT_JOB, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Actor(Actor.Kind.SYSTEM, Optional.of("x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Actor(Actor.Kind.UNATTRIBUTED, Optional.of("x")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anEventIsRevertibleWhenItChangedTheFinding() {
        FindingSnapshot s = full();
        assertThat(event(Optional.of(s), Optional.of(s)).revertible()).isFalse();
        assertThat(event(Optional.empty(), Optional.of(s)).revertible()).isTrue();
        assertThat(event(Optional.of(s), Optional.empty()).revertible()).isFalse();
    }

    @Test
    void aFilterKeepsTheKindsAndOperationsItNames() {
        FindingEvent byUser = event(Optional.empty(), Optional.of(full()));

        assertThat(FindingEvents.Filter.all().keeps(byUser)).isTrue();
        assertThat(new FindingEvents.Filter(Set.of(Actor.Kind.USER), Set.of()).keeps(byUser))
                .isTrue();
        assertThat(new FindingEvents.Filter(Set.of(Actor.Kind.SYSTEM), Set.of()).keeps(byUser))
                .isFalse();
        assertThat(new FindingEvents.Filter(Set.of(), Set.of(EventOperation.MERGED)).keeps(byUser))
                .isFalse();
    }

    private static FindingEvent event(Optional<FindingSnapshot> before, Optional<FindingSnapshot> after) {
        return new FindingEvent(
                "01J00000000000000000000001",
                dev.joao.skeptic.core.model.FindingKey.of("01J00000000000000000000002"),
                dev.joao.skeptic.core.model.PrNumber.of(301),
                1,
                Instant.EPOCH,
                Actor.user("joao"),
                EventOperation.CREATED,
                Optional.empty(),
                Optional.empty(),
                before,
                after,
                EventRefs.none(),
                false);
    }
}
