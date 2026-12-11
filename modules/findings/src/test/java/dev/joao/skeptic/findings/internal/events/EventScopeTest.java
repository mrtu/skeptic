package dev.joao.skeptic.findings.internal.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.events.FindingEvents;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import dev.joao.skeptic.findings.testing.AllowUnattributedEvents;
import dev.joao.skeptic.store.TestDatabase;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The scopes that attribute captured changes, and the fold into one event per finding (finding-threads §4.1). */
class EventScopeTest {
    private static final PrNumber PR = PrNumber.of(7);

    private final MutableClock clock = new MutableClock();
    private final UlidGenerator ids = new UlidGenerator(clock);
    private final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    private final JdbcClient jdbc = db.jdbc();
    private final TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(db.dataSource()));
    private final EventScopes scopes = new EventScopes(jdbc, ids);
    private final FindingEvents events = FindingsModule.events(db.dataSource(), ids);

    @AfterEach
    void close() {
        db.close();
    }

    private FindingKey insert(String title) {
        FindingKey key = FindingKey.of(ids.next());
        jdbc.sql("""
                        INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin, status)
                        VALUES (?, ?, NULL, 'W', 'WARNING', ?, 'HUMAN', 'DRAFT')
                        """).param(key.value()).param(PR.value()).param(title).update();
        return key;
    }

    private void retitle(FindingKey key, String title) {
        jdbc.sql("UPDATE finding SET title = ? WHERE key = ?")
                .param(title)
                .param(key.value())
                .update();
    }

    private List<FindingKey> inScope(EventSpec spec, int findings) {
        return tx.execute(status -> scopes.within(spec, scope -> {
            List<FindingKey> keys = new java.util.ArrayList<>();
            for (int i = 0; i < findings; i++) {
                keys.add(insert("t" + i));
            }
            return keys;
        }));
    }

    private int count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Integer.class).single();
    }

    @Test
    void oneScopeTouchingThreeFindingsWritesThreeEventsInItsTransaction() {
        List<FindingKey> keys = inScope(EventSpec.of(Actor.user("joao"), EventOperation.EDIT_MADE), 3);

        assertThat(events.ofPr(PR, Optional.empty(), 10, FindingEvents.Filter.all()))
                .hasSize(3)
                .allSatisfy(e -> {
                    assertThat(e.actor()).isEqualTo(Actor.user("joao"));
                    assertThat(e.operation()).isEqualTo(EventOperation.CREATED);
                    assertThat(e.seq()).isEqualTo(1);
                })
                .extracting(FindingEvent::finding)
                .containsExactlyInAnyOrderElementsOf(keys);
        assertThat(count("finding_change")).isZero();
        assertThat(count("finding_event_scope")).isZero();
    }

    @Test
    void aRolledBackTransactionLeavesNoEventAndNoChange() {
        assertThatThrownBy(() -> tx.executeWithoutResult(
                        status -> scopes.within(EventSpec.of(Actor.system(), EventOperation.MERGED), scope -> {
                            insert("a");
                            insert("b");
                            throw new IllegalStateException("the change failed");
                        })))
                .hasMessage("the change failed");

        assertThat(count("finding")).isZero();
        assertThat(count("finding_event")).isZero();
        assertThat(count("finding_change")).isZero();
        assertThat(count("finding_event_scope")).isZero();
    }

    @Test
    void aRollbackAfterTheScopeClosedTakesItsEventsWithIt() {
        tx.executeWithoutResult(status -> {
            scopes.within(EventSpec.of(Actor.system(), EventOperation.MERGED), scope -> insert("a"));
            status.setRollbackOnly();
        });

        assertThat(count("finding_event")).isZero();
        assertThat(count("finding_change")).isZero();
    }

    @Test
    void aScopeNeedsTheChangesTransaction() {
        assertThatThrownBy(() -> scopes.within(EventSpec.of(Actor.system(), EventOperation.MERGED), scope -> 1))
                .isInstanceOf(IllegalStateException.class);
        assertThat(count("finding_event_scope")).isZero();
    }

    @Test
    void aScopeInsideAnotherAttributesItsOwnChanges() {
        FindingKey[] keys = new FindingKey[2];
        tx.executeWithoutResult(status ->
                scopes.within(EventSpec.of(Actor.reviewJob(JobId.of(ids.next())), EventOperation.MERGED), outer -> {
                    keys[0] = insert("outer");
                    scopes.within(EventSpec.of(Actor.user("joao"), EventOperation.EDIT_MADE), inner -> {
                        keys[1] = insert("inner");
                        return 1;
                    });
                    retitle(keys[0], "outer again");
                    return 1;
                }));

        assertThat(events.of(keys[0], Optional.empty(), 10)).singleElement().satisfies(e -> {
            assertThat(e.actor().kind()).isEqualTo(Actor.Kind.REVIEW_JOB);
            assertThat(e.after().map(FindingSnapshot::title)).contains("outer again");
        });
        assertThat(events.of(keys[1], Optional.empty(), 10))
                .singleElement()
                .satisfies(e -> assertThat(e.actor()).isEqualTo(Actor.user("joao")));
    }

    @Test
    void changesThatLeaveEveryRowAsItWasWriteNoEvent() {
        FindingKey key =
                inScope(EventSpec.of(Actor.system(), EventOperation.MERGED), 1).getFirst();

        tx.executeWithoutResult(status -> scopes.within(EventSpec.of(Actor.system(), EventOperation.MERGED), s -> {
            retitle(key, "changed");
            retitle(key, "t0");
            return 1;
        }));

        assertThat(events.of(key, Optional.empty(), 10)).hasSize(1);
    }

    @Test
    void theBeforeIsTheFirstStateAndTheAfterTheLast() {
        FindingKey key =
                inScope(EventSpec.of(Actor.system(), EventOperation.MERGED), 1).getFirst();

        tx.executeWithoutResult(status -> scopes.within(EventSpec.of(Actor.system(), EventOperation.MERGED), s -> {
            retitle(key, "second");
            retitle(key, "third");
            s.note(key, Optional.empty(), Optional.of("said by the method"), EventRefs.job(JobId.of(ids.next())));
            return 1;
        }));

        FindingEvent e = events.of(key, Optional.empty(), 10).getFirst();
        assertThat(e.seq()).isEqualTo(2);
        assertThat(e.before().map(FindingSnapshot::title)).contains("t0");
        assertThat(e.after().map(FindingSnapshot::title)).contains("third");
        assertThat(e.reason()).contains("said by the method");
        assertThat(e.refs().job()).isPresent();
    }

    @Test
    void eventsAreNeverUpdatedOrDeleted() {
        inScope(EventSpec.of(Actor.system(), EventOperation.MERGED), 1);

        assertThatThrownBy(
                        () -> jdbc.sql("UPDATE finding_event SET reason = 'x'").update())
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM finding_event").update()).hasMessageContaining("append-only");
    }

    @Test
    void aHugeRowIsCappedInTheChangeAndTheSnapshot() {
        String where = "x".repeat(40_000);
        FindingKey key =
                inScope(EventSpec.of(Actor.system(), EventOperation.MERGED), 1).getFirst();
        Integer[] largest = new Integer[1];

        tx.executeWithoutResult(status -> scopes.within(EventSpec.of(Actor.system(), EventOperation.MERGED), s -> {
            jdbc.sql("UPDATE finding SET merged_where = ? WHERE key = ?")
                    .param(where)
                    .param(key.value())
                    .update();
            largest[0] = jdbc.sql("""
                            SELECT MAX(length(CAST(old_json AS BLOB)) + length(CAST(COALESCE(new_json, '') AS BLOB)))
                            FROM finding_change
                            """).query(Integer.class).single();
            return 1;
        }));

        assertThat(largest[0]).isLessThanOrEqualTo(16 * 1024);
        assertThat(jdbc.sql("SELECT MAX(length(CAST(after_json AS BLOB))) FROM finding_event")
                        .query(Integer.class)
                        .single())
                .isLessThanOrEqualTo(SnapshotJson.MAX_BYTES);
        FindingEvent e = events.of(key, Optional.empty(), 10).getFirst();
        assertThat(e.after()).hasValueSatisfying(s -> assertThat(s.truncated()).isTrue());
    }

    @Test
    @AllowUnattributedEvents("the unattributed path itself")
    void aChangeOutsideAnyScopeIsFoldedIntoAnUnattributedEventByTheNextScope() {
        FindingKey key =
                inScope(EventSpec.of(Actor.system(), EventOperation.MERGED), 1).getFirst();
        retitle(key, "by raw SQL");
        assertThat(count("finding_change")).isEqualTo(1);

        inScope(EventSpec.of(Actor.system(), EventOperation.MERGED), 1);

        FindingEvent e = events.of(key, Optional.empty(), 10).getFirst();
        assertThat(e.actor()).isEqualTo(Actor.unattributed());
        assertThat(e.operation()).isEqualTo(EventOperation.CHANGED);
        assertThat(e.before().map(FindingSnapshot::title)).contains("t0");
        assertThat(e.after().map(FindingSnapshot::title)).contains("by raw SQL");
        assertThat(count("finding_change")).isZero();
    }

    @Test
    @AllowUnattributedEvents("the unattributed path itself")
    void aChangeOutsideAnyScopeIsFoldedOnRead() {
        FindingKey key = insert("raw");

        assertThat(events.of(key, Optional.empty(), 10)).singleElement().satisfies(e -> {
            assertThat(e.actor()).isEqualTo(Actor.unattributed());
            assertThat(e.operation()).isEqualTo(EventOperation.CHANGED);
            assertThat(e.before()).isEmpty();
        });
        assertThat(count("finding_change")).isZero();
    }

    @Test
    void readsAreNewestFirstPagedByIdAndFilteredByActorAndOperation() {
        FindingKey key =
                inScope(EventSpec.of(Actor.system(), EventOperation.MERGED), 1).getFirst();
        for (int i = 1; i <= 4; i++) {
            clock.advance(Duration.ofSeconds(1));
            int n = i;
            tx.executeWithoutResult(status -> scopes.within(
                    EventSpec.of(n % 2 == 0 ? Actor.user("joao") : Actor.system(), EventOperation.EDIT_MADE), s -> {
                        retitle(key, "v" + n);
                        return 1;
                    }));
        }

        List<FindingEvent> all = events.of(key, Optional.empty(), 10);
        assertThat(all).extracting(FindingEvent::seq).containsExactly(5, 4, 3, 2, 1);
        assertThat(all).extracting(FindingEvent::id).isSortedAccordingTo(java.util.Comparator.reverseOrder());
        assertThat(events.of(key, Optional.empty(), 2))
                .extracting(FindingEvent::seq)
                .containsExactly(5, 4);
        assertThat(events.of(key, Optional.of(all.get(1).id()), 2))
                .extracting(FindingEvent::seq)
                .containsExactly(3, 2);
        assertThat(events.ofPr(
                        PR,
                        Optional.empty(),
                        10,
                        new FindingEvents.Filter(Set.of(Actor.Kind.USER), Set.of(EventOperation.EDIT_MADE))))
                .extracting(FindingEvent::seq)
                .containsExactly(5, 3);
        assertThat(events.ofPr(
                        PR, Optional.empty(), 10, new FindingEvents.Filter(Set.of(), Set.of(EventOperation.CREATED))))
                .extracting(FindingEvent::seq)
                .containsExactly(1);
        assertThat(events.ofPr(PrNumber.of(8), Optional.empty(), 10, FindingEvents.Filter.all()))
                .isEmpty();
        assertThatThrownBy(() -> events.of(key, Optional.empty(), 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anEventAtTheSameMomentAsTheNewestSortsAfterIt() {
        String newest = "01J00000000000000000000ZZZ";

        assertThat(EventScopes.after(newest)).isEqualTo("01J00000000000000000001000");
        assertThat(EventScopes.after("01J00000000000000000000001")).isEqualTo("01J00000000000000000000002");
    }

    @Test
    void anEventFromAGeneratorBehindTheNewestStillSortsAfterIt() {
        FindingKey key =
                inScope(EventSpec.of(Actor.system(), EventOperation.MERGED), 1).getFirst();
        clock.advance(Duration.ofHours(-1));
        EventScopes behind = new EventScopes(jdbc, new UlidGenerator(new MutableClock(clock.instant())));

        tx.executeWithoutResult(status -> behind.within(EventSpec.of(Actor.system(), EventOperation.MERGED), s -> {
            retitle(key, "later");
            return 1;
        }));

        assertThat(events.of(key, Optional.empty(), 10))
                .extracting(FindingEvent::seq)
                .containsExactly(2, 1);
    }

    @Test
    @AllowUnattributedEvents("a failed scope's changes, kept by a caller that went on, are no one's")
    void aScopeWhoseWorkFailedAttributesNothingMoreWhenTheTransactionGoesOn() {
        FindingKey[] keys = new FindingKey[2];
        tx.executeWithoutResult(status -> {
            try {
                scopes.within(EventSpec.of(Actor.user("joao"), EventOperation.EDIT_MADE), s -> {
                    keys[0] = insert("before the failure");
                    throw new IllegalStateException("failed");
                });
            } catch (IllegalStateException expected) {
                // The caller goes on in the same transaction
            }
            keys[1] = insert("after it");
        });

        assertThat(count("finding_event_scope")).isZero();
        for (FindingKey key : keys) {
            assertThat(events.of(key, Optional.empty(), 10))
                    .singleElement()
                    .satisfies(e -> assertThat(e.actor()).isEqualTo(Actor.unattributed()));
        }
    }

    @Test
    void aLaterNoteOfTheSameFindingAddsToTheEarlierOne() {
        FindingKey key =
                inScope(EventSpec.of(Actor.system(), EventOperation.MERGED), 1).getFirst();
        JobId job = JobId.of(ids.next());

        tx.executeWithoutResult(status -> scopes.within(EventSpec.of(Actor.system(), EventOperation.MERGED), s -> {
            retitle(key, "changed");
            s.note(key, Optional.of(EventOperation.EXPORTED), Optional.of("first"), EventRefs.job(job));
            s.note(key, Optional.empty(), Optional.empty(), EventRefs.none());
            s.note(key, Optional.of(EventOperation.LAPSED), Optional.empty(), EventRefs.none());
            return 1;
        }));

        FindingEvent e = events.of(key, Optional.empty(), 1).getFirst();
        assertThat(e.operation()).isEqualTo(EventOperation.LAPSED);
        assertThat(e.reason()).contains("first");
        assertThat(e.refs().job()).contains(job);
    }

    @Test
    void aChangeToARowOfAFindingTheStoreLacksTakesThePrFromTheRow() {
        FindingKey key = FindingKey.of(ids.next());

        tx.executeWithoutResult(status ->
                scopes.within(EventSpec.of(Actor.user("joao"), EventOperation.EDIT_MADE), s -> {
                    jdbc.sql("""
                            INSERT INTO pending_edit (id, pr_number, finding_key, kind, payload_json, created_by,
                                created_at, state)
                            VALUES (?, 7, ?, 'SEVERITY', '{}', 'joao', '2026-01-01T00:00:00Z', 'PENDING')
                            """).param(ids.next()).param(key.value()).update();
                    return 1;
                }));

        assertThat(events.of(key, Optional.empty(), 10)).singleElement().satisfies(e -> {
            assertThat(e.pr()).isEqualTo(PR);
            assertThat(e.before()).isEmpty();
            assertThat(e.after()).isEmpty();
            assertThat(e.operation()).isEqualTo(EventOperation.EDIT_MADE);
        });
    }

    @Test
    void aPageIsOneToFiveHundredEvents() {
        FindingKey key =
                inScope(EventSpec.of(Actor.system(), EventOperation.MERGED), 1).getFirst();

        assertThat(events.of(key, Optional.empty(), FindingEvents.MAX_LIMIT)).hasSize(1);
        assertThat(events.of(key, Optional.empty(), 1)).hasSize(1);
        assertThatThrownBy(() -> events.of(key, Optional.empty(), FindingEvents.MAX_LIMIT + 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> events.ofPr(PR, Optional.empty(), 0, FindingEvents.Filter.all()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
