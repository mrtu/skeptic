package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * The SSE relay against a queue and an event stream whose reads a test interleaves (Fable review of wave 2b, J1 and
 * J2): the stream never ends before the job's terminal event was sent, and a client that stops reading holds up only
 * its own stream. Sends run on an executor the test drives, or on the production one.
 */
class JobEventsRelayTest {
    private static final JobId JOB = JobId.of("01J00000000000000000000001");
    private static final JobId OTHER = JobId.of("01J00000000000000000000002");

    private final FakeJobs fake = new FakeJobs();
    private final ManualExecutor executor = new ManualExecutor();
    private final JobEventsController controller = new JobEventsController(fake.queue, fake.events, executor);

    @Test
    void aJobThatEndsWhileStreamingEndsTheStreamOnlyAfterItsTerminalEvent() {
        fake.put(FakeJobs.job(JOB.value(), JobType.SYNC, 1, JobStatus.RUNNING));
        fake.store(JOB, "queued");
        fake.store(JOB, "started");
        RecordingEmitter emitter = new RecordingEmitter();
        controller.open(JOB, emitter, 0);
        executor.runAll();
        assertThat(emitter.names()).containsExactly("job-event", "job-event", "job");

        // The status is visible before its event: a reader on another connection can see this
        fake.status(JOB, JobStatus.SUCCEEDED);
        fake.notifyListeners(fake.store(JOB, "tool-use"));
        executor.runAll();
        assertThat(emitter.names()).doesNotContain("end");
        assertThat(emitter.completed).isFalse();

        fake.notifyListeners(fake.store(JOB, "succeeded"));
        executor.runAll();

        assertThat(emitter.sent)
                .extracting(Sent::label)
                .endsWith("job-event:tool-use", "job:SUCCEEDED", "job-event:succeeded", "end:SUCCEEDED");
        assertThat(emitter.completed).isTrue();
    }

    @Test
    void aJobThatHadEndedWhenTheStreamOpenedEndsAfterTheReplay() {
        fake.put(FakeJobs.job(JOB.value(), JobType.SYNC, 1, JobStatus.ABORTED));
        fake.store(JOB, "queued");
        RecordingEmitter emitter = new RecordingEmitter();

        controller.open(JOB, emitter, 0);
        executor.runAll();

        assertThat(emitter.sent)
                .extracting(Sent::label)
                .containsExactly("job-event:queued", "job:ABORTED", "end:ABORTED");
        assertThat(emitter.completed).isTrue();
    }

    @Test
    void theTerminalEventOfAnEarlierAttemptDoesNotEndTheStreamOfAResumedJob() {
        fake.put(FakeJobs.job(JOB.value(), JobType.REVIEW, 1, JobStatus.RUNNING));
        for (String type : List.of("queued", "started", "budget-exceeded", "resumed", "started")) {
            fake.store(JOB, type);
        }
        RecordingEmitter emitter = new RecordingEmitter();
        controller.open(JOB, emitter, 0);
        executor.runAll();

        fake.status(JOB, JobStatus.SUCCEEDED);
        fake.notifyListeners(fake.store(JOB, "tool-use"));
        executor.runAll();
        assertThat(emitter.names()).doesNotContain("end");

        fake.notifyListeners(fake.store(JOB, "succeeded"));
        executor.runAll();
        assertThat(emitter.sent).extracting(Sent::label).endsWith("job-event:succeeded", "end:SUCCEEDED");
    }

    @Test
    void eventsOfOtherJobsDoNotWakeTheStreamAndAClosedStreamStopsListening() {
        fake.put(FakeJobs.job(JOB.value(), JobType.SYNC, 1, JobStatus.RUNNING));
        fake.put(FakeJobs.job(OTHER.value(), JobType.SYNC, 2, JobStatus.RUNNING));
        RecordingEmitter emitter = new RecordingEmitter();
        controller.open(JOB, emitter, 0);
        executor.runAll();

        fake.notifyListeners(fake.store(OTHER, "started"));
        assertThat(executor.pending()).isZero();

        emitter.failNextSend = true;
        fake.notifyListeners(fake.store(JOB, "started"));
        executor.runAll();
        fake.notifyListeners(fake.store(JOB, "tool-use"));
        assertThat(executor.pending())
                .as("the relay unsubscribed after the client went away")
                .isZero();
    }

    @Test
    void clientsThatStopReadingDoNotHoldUpOtherStreams() throws Exception {
        JobEventsController production = new JobEventsController(fake.queue, fake.events);
        CountDownLatch unblock = new CountDownLatch(1);
        try {
            fake.put(FakeJobs.job(JOB.value(), JobType.SYNC, 1, JobStatus.RUNNING));
            fake.put(FakeJobs.job(OTHER.value(), JobType.SYNC, 2, JobStatus.RUNNING));
            fake.store(JOB, "queued");
            CountDownLatch stuck = new CountDownLatch(8);
            for (int i = 0; i < 8; i++) {
                production.open(JOB, new StuckEmitter(stuck, unblock), 0);
            }
            assertThat(stuck.await(10, TimeUnit.SECONDS))
                    .as("eight sends blocked")
                    .isTrue();

            RecordingEmitter reader = new RecordingEmitter();
            production.open(OTHER, reader, 0);
            fake.notifyListeners(fake.store(OTHER, "started"));

            assertThat(reader.received.await(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            unblock.countDown();
            production.destroy();
        }
    }

    @Test
    void terminalEventTypesAreOnePerTerminalStatus() {
        assertThat(JobEventsController.TERMINAL_EVENTS)
                .containsExactlyInAnyOrder(
                        "succeeded",
                        "failed",
                        "needs-attention",
                        "aborted",
                        "cancelled",
                        "interrupted",
                        "budget-exceeded");
    }

    record Sent(String name, String data) {
        String label() {
            return name + ":" + data;
        }
    }

    /** Records what is sent: the event name, and the event type of a job event or the status of a job. */
    static class RecordingEmitter extends SseEmitter {
        private static final Pattern NAME = Pattern.compile("event:(\\S+)");

        final List<Sent> sent = new CopyOnWriteArrayList<>();
        final CountDownLatch received = new CountDownLatch(1);
        volatile boolean completed;
        volatile boolean failNextSend;

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            if (failNextSend) {
                throw new IOException("client went away");
            }
            String name = "";
            String data = "";
            for (ResponseBodyEmitter.DataWithMediaType part : builder.build()) {
                Object value = part.getData();
                if (value instanceof String text) {
                    Matcher m = NAME.matcher(text);
                    if (m.find()) {
                        name = m.group(1);
                    }
                } else if (value instanceof JobJson.Event event) {
                    data = event.type();
                } else if (value instanceof JobJson job) {
                    data = job.status().name();
                }
            }
            sent.add(new Sent(name, data));
            received.countDown();
        }

        @Override
        public void complete() {
            completed = true;
        }

        List<String> names() {
            return sent.stream().map(Sent::name).toList();
        }
    }

    /** A client that stopped reading: its first send blocks until the test ends. */
    static final class StuckEmitter extends SseEmitter {
        private final CountDownLatch stuck;
        private final CountDownLatch unblock;

        StuckEmitter(CountDownLatch stuck, CountDownLatch unblock) {
            this.stuck = stuck;
            this.unblock = unblock;
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            stuck.countDown();
            try {
                unblock.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        }
    }

    /** Runs submitted tasks only when the test says, on the test's thread. */
    static final class ManualExecutor extends AbstractExecutorService {
        private final Queue<Runnable> tasks = new ArrayDeque<>();

        @Override
        public synchronized void execute(Runnable command) {
            tasks.add(command);
        }

        void runAll() {
            Runnable next;
            while ((next = poll()) != null) {
                next.run();
            }
        }

        synchronized int pending() {
            return tasks.size();
        }

        private synchronized Runnable poll() {
            return tasks.poll();
        }

        @Override
        public void shutdown() {}

        @Override
        public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }
    }
}
