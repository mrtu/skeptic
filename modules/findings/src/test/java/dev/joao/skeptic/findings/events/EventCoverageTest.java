package dev.joao.skeptic.findings.events;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.testing.EventCoverage;
import dev.joao.skeptic.store.ModuleSchema;
import dev.joao.skeptic.store.TestDatabase;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Every findings table that holds a finding key has the history triggers, or an entry here that says why not
 * (finding-threads §4.1): a new table cannot slip past the log.
 */
class EventCoverageTest {
    /** The findings tables with a finding key and no history triggers, each with the reason. */
    static final Map<String, String> ALLOWED = Map.of(
            "finding_event", "the log itself, append-only by its own triggers",
            "finding_change", "what the triggers capture, folded into finding_event by the scope that made it",
            "review_draft", "the GitHub draft the user prepares is generated from findings, not finding state",
            "ask_reply", "an ASK job's reply until the job is sealed, posted to thread_message then, with its event");

    @Test
    void everyTableWithAFindingKeyHasTheHistoryTriggers() {
        try (TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA)) {
            assertThat(EventCoverage.keyed(db.jdbc()))
                    .contains(
                            "finding",
                            "finding_anchor",
                            "finding_flow",
                            "pending_edit",
                            "disposition",
                            "finding_submission",
                            "thread_message");
            assertThat(EventCoverage.uncovered(db.dataSource(), ALLOWED)).isEmpty();
        }
    }

    @Test
    void aMigrationThatAddsAFindingTableWithoutTriggersFails() {
        try (TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA, new ModuleSchema("historycoverage", 31))) {
            assertThat(EventCoverage.uncovered(db.dataSource(), ALLOWED))
                    .containsExactly(
                            "finding_note has no history trigger after INSERT, UPDATE, DELETE",
                            "finding_tag has no history trigger after UPDATE, DELETE");
        }
    }

    @Test
    void anAllowListEntryExemptsATable() {
        try (TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA)) {
            Map<String, String> without = new java.util.HashMap<>(ALLOWED);
            without.remove("finding_event");

            assertThat(EventCoverage.uncovered(db.dataSource(), without))
                    .containsExactly("finding_event has no history trigger after INSERT, UPDATE, DELETE");
        }
    }
}
