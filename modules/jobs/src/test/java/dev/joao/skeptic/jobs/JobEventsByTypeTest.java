package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Events read by type, however many other events a job has (wave UXa review, UX4-7 and UX3-4): a review's export
 * event is found behind thousands of tool calls, and a list of PRs reads one kind of event of many jobs at once.
 */
class JobEventsByTypeTest {

    private TestDatabase db;
    private MutableClock clock;
    private JobEventsImpl events;
    private UlidGenerator ids;

    @BeforeEach
    void setUp() {
        db = TestDatabase.create(JobsModule.SCHEMA);
        clock = new MutableClock();
        events = new JobEventsImpl(db.dataSource(), clock);
        ids = new UlidGenerator(clock, new Random(7));
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    private JobId job() {
        JobId id = JobId.of(ids.next());
        db.jdbc().sql("""
                        INSERT INTO job (id, type, params_json, params_hash, status, priority, created_at)
                        VALUES (?, 'REVIEW', '{}', 'hash', 'RUNNING', 1, ?)
                        """).param(id.value()).param(clock.instant().toString()).update();
        return id;
    }

    @Test
    void anEventOfATypeIsFoundBehindAnyNumberOfOthers() {
        JobId review = job();
        events.emit(review, "export-outcome", "exported: 2 edits");
        for (int i = 0; i < 2_500; i++) {
            events.emit(review, "tool-use", "Read " + i);
        }
        events.emit(review, "review-outcome", "succeeded");

        List<JobEvent> found = events.ofTypes(review, Set.of("export-outcome", "export-skipped"), 10);

        assertThat(found).extracting(JobEvent::summary).containsExactly("exported: 2 edits");
        assertThat(events.latest(review, 50))
                .as("the latest events no longer hold it")
                .noneMatch(e -> e.type().equals("export-outcome"));
    }

    @Test
    void theNewestOfATypeAreKeptInOrderUpToTheLimit() {
        JobId review = job();
        for (int i = 1; i <= 5; i++) {
            events.emit(review, "log-entry", "entry " + i);
            events.emit(review, "tool-use", "noise " + i);
        }

        assertThat(events.ofTypes(review, Set.of("log-entry"), 2))
                .extracting(JobEvent::summary)
                .containsExactly("entry 4", "entry 5");
        assertThat(events.ofTypes(review, Set.of(), 2)).isEmpty();
        assertThat(events.ofTypes(review, Set.of("log-entry"), 0)).isEmpty();
    }

    @Test
    void manyJobsAreReadAtOnceAndAJobWithoutSuchEventsIsLeftOut() {
        JobId first = job();
        JobId second = job();
        JobId third = job();
        events.emit(first, "log-entry", "first's");
        events.emit(second, "tool-use", "not this");
        events.emit(third, "log-entry", "third's a");
        events.emit(third, "log-entry", "third's b");

        Map<JobId, List<JobEvent>> found = events.ofTypes(List.of(first, second, third), Set.of("log-entry"));

        assertThat(found).containsOnlyKeys(first, third);
        assertThat(found.get(third)).extracting(JobEvent::summary).containsExactly("third's a", "third's b");
        assertThat(events.ofTypes(List.of(), Set.of("log-entry"))).isEmpty();
    }

    /**
     * Wave UXa review, UX4-7: nothing pruned {@code job_event}, three rows a tool call. The step events of jobs that
     * ended before the cut-off go, the kinds kept (outcomes, the entries a run wrote) stay, and a running job's stay.
     */
    @Test
    void theStepsOfJobsEndedBeforeTheCutOffArePrunedAndTheKeptKindsStay() {
        JobId old = job();
        JobId running = job();
        events.emit(old, "tool-use", "Read");
        events.emit(old, "review-outcome", "succeeded");
        events.emit(running, "tool-use", "Grep");
        db.jdbc()
                .sql("UPDATE job SET status = 'SUCCEEDED', finished_at = ? WHERE id = ?")
                .param(clock.instant().toString())
                .param(old.value())
                .update();

        assertThat(events.prune(clock.instant(), Set.of("review-outcome")))
                .as("ended at the cut-off is not before it")
                .isZero();
        int pruned = events.prune(clock.instant().plusSeconds(1), Set.of("review-outcome"));

        assertThat(pruned).isEqualTo(1);
        assertThat(events.after(old, 0)).extracting(JobEvent::type).containsExactly("review-outcome");
        assertThat(events.after(running, 0)).extracting(JobEvent::type).containsExactly("tool-use");
    }

    @Test
    void theInterfacesDefaultsAgreeWithTheStore() {
        JobId review = job();
        events.emit(review, "log-entry", "one");
        events.emit(review, "tool-use", "two");
        events.emit(review, "log-entry", "three");
        JobEventStream plain = new JobEventStream() {
            @Override
            public JobEvent emit(JobId job, String type, String summary, java.util.OptionalLong traceOffset) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<JobEvent> after(JobId job, long afterSequence) {
                return events.after(job, afterSequence);
            }

            @Override
            public List<JobEvent> latest(JobId job, int limit) {
                return events.latest(job, limit);
            }

            @Override
            public Subscription subscribe(java.util.function.Consumer<JobEvent> listener) {
                return () -> {};
            }
        };

        assertThat(plain.ofTypes(review, Set.of("log-entry"), 1))
                .isEqualTo(events.ofTypes(review, Set.of("log-entry"), 1));
        assertThat(plain.ofTypes(List.of(review), Set.of("log-entry")))
                .isEqualTo(events.ofTypes(List.of(review), Set.of("log-entry")));
    }
}
