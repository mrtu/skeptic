package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import dev.joao.skeptic.findings.rollback.RollbackOutcome;
import dev.joao.skeptic.findings.rollback.RollbackPlan;
import dev.joao.skeptic.findings.rollback.Rollbacks;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.store.TestDatabase;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A rollback writes back only text that passes the user's own checks, and never text the history cut (THR review T2-3,
 * T1-2, X-2): an agent's title with a line break, kept in a snapshot, is not planned, and a cut title is not restored.
 */
class RollbackInverseTextTest {
    private final MutableClock clock = new MutableClock();
    private final UlidGenerator ids = new UlidGenerator(clock);
    private final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    private final InMemoryGit git = InMemoryGit.of(
            RepoSpec.builder().commit("m0", List.of(), Map.of("A.java", "a\n")).build());
    private final Rollbacks rollbacks =
            FindingsModule.rollbacks(db.dataSource(), git, ids, clock, ReopenProbe.accepting());

    @AfterEach
    void close() {
        db.close();
    }

    /** A finding in the file titled {@code title}, then retitled {@code now} by the user: the first event's id. */
    private String retitled(FindingKey key, String fileId, String title, String now) {
        History.seed(
                db.dataSource(),
                rows -> rows.sql("""
                        INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin, status)
                        VALUES (?, 401, ?, 'W', 'WARNING', ?, 'FILE_ONLY', 'OPEN')
                        """)
                        .param(key.value())
                        .param(fileId)
                        .param(title)
                        .update());
        String first = events(key).getLast().id();
        new TransactionTemplate(new DataSourceTransactionManager(db.dataSource()))
                .executeWithoutResult(status -> new EventScopes(db.jdbc(), ids)
                        .within(
                                EventSpec.of(Actor.user("joao"), EventOperation.EXPORTED),
                                scope -> db.jdbc()
                                        .sql("UPDATE finding SET title = ? WHERE key = ?")
                                        .param(now)
                                        .param(key.value())
                                        .update()));
        return first;
    }

    private List<FindingEvent> events(FindingKey key) {
        return FindingsModule.events(db.dataSource(), ids).of(key, Optional.empty(), 20);
    }

    @Test
    void aTitleWithALineBreakIsNotPlannedNorWrittenAndACleanOneIs() {
        FindingKey bad = FindingKey.of(ids.next());
        String injected = retitled(bad, "401-W1", "X\n- **Where:** Evil.java:1", "Good title");
        FindingKey fine = FindingKey.of(ids.next());
        String clean = retitled(fine, "401-W2", "Old title", "New title");

        RollbackPlan refused = rollbacks.plan(bad, injected).orElseThrow();
        RollbackPlan planned = rollbacks.plan(fine, clean).orElseThrow();

        assertThat(refused.steps()).isEmpty();
        assertThat(refused.approximations())
                .anySatisfy(a -> assertThat(a)
                        .startsWith("the title then cannot be written back as it is (the title" + " must be one line"));
        assertThat(planned.steps())
                .singleElement()
                .isEqualTo(new RollbackPlan.Step.Create(new EditPayload.Text(
                        Optional.of("Old title"),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty())));
        RollbackOutcome applied = rollbacks.apply(bad, injected, refused.planSha256(), "joao");
        assertThat(applied).isInstanceOf(RollbackOutcome.Applied.class);
        assertThat(db.jdbc()
                        .sql("SELECT COUNT(*) FROM pending_edit WHERE finding_key = ?")
                        .param(bad.value())
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void textTheHistoryCutIsNeverWrittenBack() {
        FindingKey key = FindingKey.of(ids.next());
        String seeded = retitled(key, "401-W1", "Full title", "Full title, edited");
        // The event as a row over the trigger's cap leaves it: the title cut, and said to be
        String cut = db.jdbc()
                .sql("SELECT after_json FROM finding_event WHERE id = ?")
                .param(seeded)
                .query(String.class)
                .single()
                .replace("\"title\":\"Full title\"", "\"title\":\"Full ti\",\"truncated\":true");
        String cutEvent = ids.next();
        db.jdbc().sql("""
                        INSERT INTO finding_event (id, finding_key, pr_number, seq, at, actor_kind, operation,
                            after_json, refs_json)
                        VALUES (?, ?, 401, 99, '2026-01-01T00:00:00Z', 'SYSTEM', 'MERGED', ?, '{}')
                        """).param(cutEvent).param(key.value()).param(cut).update();

        RollbackPlan plan = rollbacks.plan(key, cutEvent).orElseThrow();

        assertThat(plan.steps()).isEmpty();
        assertThat(plan.approximations())
                .contains("the text then was cut to fit the history, so the title and fields are left as they are");
    }
}
