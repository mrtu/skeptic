package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.jobs.Enqueued;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;

/**
 * The jobs controller over a queue whose answers a test sets (review of wave 2b, J3 and J4): 200 or 202 is what the
 * queue says, not a before-and-after read, and the detail reads only the latest events.
 */
class JobsControllerTest {
    private static final JobId ID = JobId.of("01J00000000000000000000001");

    private final FakeJobs fake = new FakeJobs();
    private final JobsController controller = new JobsController(
            fake.queue,
            fake.events,
            JobHandlers.of(List.of(new JobHandlers.Registration(JobType.ANALYSE, new NoOp()))),
            new InMemoryPrSnapshots());

    @Test
    void anIdenticalJobThatAnotherRequestCreatedIsAnsweredWith200() {
        // The duplicate was created by a concurrent request after this one could have looked: only the queue knows
        Job existing = FakeJobs.job(ID.value(), JobType.ANALYSE, 7, JobStatus.QUEUED);
        fake.submit = request -> new Enqueued(existing, false);

        ResponseEntity<JobJson> response = controller.create(new NewJobs.NewJob(JobType.ANALYSE, 7, null, Map.of()));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().id()).isEqualTo(ID.value());
    }

    @Test
    void aNewJobIsAnsweredWith202EvenWhenTheListAlreadyHasIt() {
        Job created = fake.put(FakeJobs.job(ID.value(), JobType.ANALYSE, 7, JobStatus.QUEUED));
        fake.submit = request -> new Enqueued(created, true);

        ResponseEntity<JobJson> response = controller.create(new NewJobs.NewJob(JobType.ANALYSE, 7, null, Map.of()));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    }

    @Test
    void aTypeWithoutAHandlerIsRefusedWithATypedCode() {
        assertThatThrownBy(() -> controller.create(new NewJobs.NewJob(JobType.REVIEW, 7, null, Map.of())))
                .isInstanceOfSatisfying(ErrorResponseException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getBody().getProperties()).containsEntry(ApiProblems.CODE, "NO_HANDLER");
                    assertThat(e.getBody().getDetail()).isEqualTo("No handler for REVIEW jobs yet");
                });
        fake.put(FakeJobs.job(ID.value(), JobType.REVIEW, 7, JobStatus.BUDGET_EXCEEDED));
        assertThatThrownBy(() -> controller.resume(ID.value()))
                .isInstanceOfSatisfying(ErrorResponseException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getBody().getProperties()).containsEntry(ApiProblems.CODE, "NO_HANDLER");
                });
    }

    @Test
    void theDetailCarriesTheLatestEventsReadWithALimit() {
        fake.put(FakeJobs.job(ID.value(), JobType.ANALYSE, 7, JobStatus.RUNNING));
        for (int i = 1; i <= JobsController.RECENT_EVENTS + 10; i++) {
            fake.store(ID, "e" + i);
        }
        FakeJobs.Events limitedOnly = fake.events;
        JobsController reading = new JobsController(
                fake.queue, new FailingAfter(limitedOnly), JobHandlers.of(List.of()), new InMemoryPrSnapshots());

        JobsController.JobDetail detail = reading.get(ID.value());

        assertThat(detail.recentEvents()).hasSize(JobsController.RECENT_EVENTS);
        assertThat(detail.recentEvents().getFirst().sequence()).isEqualTo(11);
        assertThat(detail.recentEvents().getLast().sequence()).isEqualTo(JobsController.RECENT_EVENTS + 10);
    }

    @Test
    void theListIsTheQueuesLatestJobsUpToTheLimit() {
        for (int i = 1; i <= 5; i++) {
            fake.put(FakeJobs.job("01J0000000000000000000000" + i, JobType.ANALYSE, 7, JobStatus.QUEUED));
        }

        assertThat(controller.list(7, null, 2))
                .extracting(JobJson::id)
                .containsExactly("01J00000000000000000000005", "01J00000000000000000000004");
    }

    /** An event stream whose whole-history read fails, so only the limited read can serve the detail. */
    private record FailingAfter(FakeJobs.Events delegate) implements dev.joao.skeptic.jobs.JobEventStream {
        @Override
        public dev.joao.skeptic.core.job.JobEvent emit(
                JobId job, String type, String summary, java.util.OptionalLong traceOffset) {
            return delegate.emit(job, type, summary, traceOffset);
        }

        @Override
        public List<dev.joao.skeptic.core.job.JobEvent> after(JobId job, long afterSequence) {
            throw new AssertionError("the detail must not read every event");
        }

        @Override
        public List<dev.joao.skeptic.core.job.JobEvent> latest(JobId job, int limit) {
            return delegate.latest(job, limit);
        }

        @Override
        public Subscription subscribe(java.util.function.Consumer<dev.joao.skeptic.core.job.JobEvent> listener) {
            return delegate.subscribe(listener);
        }
    }

    private static final class NoOp implements JobHandler {
        @Override
        public void handle(JobId job, String params, JobContext context) {}

        @Override
        public boolean isDeterministic() {
            return true;
        }
    }
}
