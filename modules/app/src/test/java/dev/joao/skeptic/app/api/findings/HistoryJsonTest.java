package dev.joao.skeptic.app.api.findings;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.findings.FindingJson.ReopenAs;
import dev.joao.skeptic.app.api.findings.HistoryJson.EditJson;
import dev.joao.skeptic.app.api.findings.HistoryJson.Edits;
import dev.joao.skeptic.app.api.findings.HistoryJson.EventJson;
import dev.joao.skeptic.app.api.prs.ReviewHistory.ReviewRunJson;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.ClosedEdit;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditOrigin;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.EditState;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * What the history serves on edit events (wave THR review, T7-2) and the keys of log-only runs (T5-3). A pending edit
 * changes no stored field, so an edit event's snapshots differ only in the pending edits: the event says what its edit
 * does, and is revertible only when what the pending edits do changed.
 */
class HistoryJsonTest {

    private static final FindingKey KEY = FindingKey.of("01JF5Q7A0000000000000F1ND1");
    private static final PrNumber PR = PrNumber.of(18287);
    private static final Instant AT = Instant.parse("2026-12-11T10:00:00Z");
    private static final EditId NIT = EditId.of("01JF5Q7A000000000000000ED1");
    private static final EditId NIT_AGAIN = EditId.of("01JF5Q7A000000000000000ED2");
    private static final EditId SUGGESTION = EditId.of("01JF5Q7A000000000000000ED3");
    private static final EditId GONE = EditId.of("01JF5Q7A000000000000000ED9");

    private static PendingEdit severity(EditId id, Severity to) {
        return new PendingEdit(id, PR, KEY, new EditPayload.SeverityChange(Severity.WARNING, to), "user", AT);
    }

    private static final Edits EDITS = new Edits(
            List.of(severity(NIT, Severity.NIT)),
            List.of(
                    new ClosedEdit(
                            severity(NIT_AGAIN, Severity.NIT),
                            EditState.UNDONE,
                            "user",
                            AT,
                            Optional.empty(),
                            Optional.empty()),
                    new ClosedEdit(
                            severity(SUGGESTION, Severity.SUGGESTION),
                            EditState.REPLACED,
                            "user",
                            AT,
                            Optional.empty(),
                            Optional.empty())),
            List.of(),
            ReopenAs.SAME_ID);

    private static FindingSnapshot snapshot(String title, EditId... pending) {
        return new FindingSnapshot(
                FindingStatus.OPEN,
                Severity.WARNING,
                Optional.empty(),
                FindingOrigin.FILE,
                title,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                false,
                Optional.of(List.of(pending)));
    }

    private static FindingEvent event(
            EventOperation operation, FindingSnapshot before, FindingSnapshot after, Optional<EditId> edit) {
        return new FindingEvent(
                "01JF5Q7A00000000000000EV01",
                KEY,
                PR,
                2,
                AT,
                Actor.user("user"),
                operation,
                Optional.empty(),
                Optional.empty(),
                Optional.of(before),
                Optional.of(after),
                edit.map(EventRefs::edit).orElse(EventRefs.none()),
                false);
    }

    @Test
    void anEditEventSaysWhatItsEditDoesThoughItsSnapshotsShowNoField() {
        EventJson json = HistoryJson.event(
                event(EventOperation.EDIT_MADE, snapshot("T"), snapshot("T", NIT), Optional.of(NIT)), EDITS);

        assertThat(json.edit())
                .contains(new EditJson(
                        NIT.value(), "severity", Map.of("from", "WARNING", "severity", "NIT"), EditOrigin.USER));
        assertThat(json.revertible()).isTrue();
    }

    @Test
    void anEditNoLongerPendingIsStillNamed() {
        EventJson json = HistoryJson.event(
                event(EventOperation.EDIT_UNDONE, snapshot("T", NIT_AGAIN), snapshot("T"), Optional.of(NIT_AGAIN)),
                EDITS);

        assertThat(json.edit()).map(EditJson::kind).contains("severity");
        assertThat(json.revertible()).isTrue();
    }

    @Test
    void anEventThatSwapsAnEditForOneThatDoesTheSameIsNotRevertible() {
        // The domain says revertible, as the pending ids changed. What the finding is, as the user sees it, did not
        FindingEvent swapped =
                event(EventOperation.EDIT_REPLACED, snapshot("T", NIT_AGAIN), snapshot("T", NIT), Optional.of(NIT));
        assertThat(swapped.revertible()).isTrue();

        assertThat(HistoryJson.event(swapped, EDITS).revertible()).isFalse();
    }

    @Test
    void anEventThatChangesWhatTheEditsDoOrTheStoredFieldsIsRevertible() {
        assertThat(HistoryJson.event(
                                event(
                                        EventOperation.EDIT_REPLACED,
                                        snapshot("T", SUGGESTION),
                                        snapshot("T", NIT),
                                        Optional.of(NIT)),
                                EDITS)
                        .revertible())
                .isTrue();
        assertThat(HistoryJson.event(
                                event(EventOperation.MERGED, snapshot("T", NIT), snapshot("U", NIT), Optional.empty()),
                                EDITS)
                        .revertible())
                .isTrue();
        // A pending edit the page cannot find is taken as a change
        assertThat(HistoryJson.event(
                                event(EventOperation.EDIT_MADE, snapshot("T"), snapshot("T", GONE), Optional.of(GONE)),
                                EDITS)
                        .revertible())
                .isTrue();
    }

    @Test
    void anEventThatChangedNothingIsNotRevertibleAndNamesNoEditItDoesNotHave() {
        EventJson json = HistoryJson.event(
                event(EventOperation.MESSAGE_POSTED, snapshot("T", NIT), snapshot("T", NIT), Optional.empty()), EDITS);

        assertThat(json.revertible()).isFalse();
        assertThat(json.edit()).isEmpty();
    }

    // ------------------------------------------------------------------ T5-3

    private static ReviewRunJson run(String date, Optional<String> job) {
        return new ReviewRunJson(
                "HUMAN_PASS",
                "FILE_LOG",
                date,
                Optional.of("e1f2c8b"),
                job,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());
    }

    @Test
    void twoLogOnlyRunsOfOneDayAtOneHeadHaveTwoKeys() {
        List<String> keys = HistoryController.runKeys(List.of(
                run("2026-12-10", Optional.empty()),
                run("2026-12-10", Optional.empty()),
                run("2026-12-10", Optional.of("01JD0REV1EW000000000000001"))));

        assertThat(new HashSet<>(keys)).hasSize(3);
        assertThat(keys.get(0)).startsWith("log-");
        assertThat(keys.get(2)).isEqualTo("01JD0REV1EW000000000000001");
    }

    @Test
    void aNewerEntryLeavesTheOlderKeysAsTheyWere() {
        List<ReviewRunJson> runs =
                new ArrayList<>(List.of(run("2026-12-10", Optional.empty()), run("2026-12-10", Optional.empty())));
        List<String> before = HistoryController.runKeys(runs);
        runs.addFirst(run("2026-12-10", Optional.empty()));

        assertThat(HistoryController.runKeys(runs).subList(1, 3)).isEqualTo(before);
    }
}
