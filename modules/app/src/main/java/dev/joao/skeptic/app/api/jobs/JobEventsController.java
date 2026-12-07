package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobOutcome;
import dev.joao.skeptic.jobs.JobQueue;
import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Job progress as server-sent events ({@code /api/jobs/{id}/events}, DESIGN §13).
 *
 * <ul>
 *   <li>{@code job-event}: a {@code JobEvent}, with the sequence number as the event id.
 *   <li>{@code job}: the {@code Job}, first on connecting and then whenever its status changes. It has no id, so a
 *       browser's {@code Last-Event-ID} stays the last sequence number.
 *   <li>{@code end}: the {@code Job} once it is terminal, then the stream closes.
 * </ul>
 *
 * <p>Events after {@code Last-Event-ID} are replayed from the store first. Every send reads the store from the
 * last sequence sent, so live events arrive in order without duplicates or gaps. The listener only schedules a
 * read: it never blocks the job's thread.
 *
 * <p>The queue stores a terminal status and its event in one transaction. A send reads the status before the
 * events, so once it sees a terminal status it also reads the event that recorded it. A job that ends while the
 * stream is open ends the stream only after an event of a terminal type was sent, and not followed by a
 * {@code resumed} or {@code requeued} event. One that had ended before the
 * stream opened ends it after the replay.
 *
 * <p>Each stream sends on its own virtual thread, at most one at a time, so a client that stops reading holds up
 * only its own stream.
 */
@Slf4j
@RestController
public class JobEventsController implements DisposableBean {

    /** A stream that stays open this long is closed. The browser reconnects with {@code Last-Event-ID}. */
    static final Duration STREAM_TIMEOUT = Duration.ofMinutes(30);

    /** Event types that record a job's ending, one per terminal status. */
    static final Set<String> TERMINAL_EVENTS = Arrays.stream(JobStatus.values())
            .filter(JobStatus::isTerminal)
            .map(JobOutcome::eventType)
            .collect(Collectors.toUnmodifiableSet());

    /** Event types that put an ended job back in the queue: {@code JobQueue.resume} and start-up recovery. */
    static final Set<String> REQUEUE_EVENTS = Set.of("resumed", "requeued");

    private final JobQueue queue;
    private final JobEventStream events;
    private final ExecutorService executor;

    @Autowired
    public JobEventsController(JobQueue queue, JobEventStream events) {
        this(
                queue,
                events,
                Executors.newThreadPerTaskExecutor(
                        Thread.ofVirtual().name("job-sse-", 0).factory()));
    }

    /** With the executor that runs the sends, for tests. */
    JobEventsController(JobQueue queue, JobEventStream events, ExecutorService executor) {
        this.queue = queue;
        this.events = events;
        this.executor = executor;
    }

    @GetMapping(path = "/api/jobs/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @PathVariable("id") String id,
            @RequestHeader(name = "Last-Event-ID", required = false) @Nullable String last) {
        if (!Ulid.isValid(id) || queue.findById(JobId.of(id)).isEmpty()) {
            throw ApiProblems.notFound("No job " + id);
        }
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT.toMillis());
        open(JobId.of(id), emitter, lastEventId(last));
        return emitter;
    }

    /** Starts relaying the job's events to the emitter, after sequence {@code lastSent}. */
    void open(JobId job, SseEmitter emitter, long lastSent) {
        new Relay(job, emitter, lastSent).open();
    }

    /** A sequence number, or 0 (replay everything) when the header is absent or not a number. */
    static long lastEventId(@Nullable String header) {
        if (header == null || header.isBlank()) {
            return 0;
        }
        try {
            return Math.max(0, Long.parseLong(header.strip()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }

    /** One open stream. Its sends run one at a time on the executor, never on the job's thread. */
    private final class Relay {
        private final JobId job;
        private final SseEmitter emitter;
        /** Pending requests for a send. The request that takes it from 0 starts the drain. */
        private final AtomicInteger requests = new AtomicInteger();

        // Touched only by the drain, which runs one at a time
        private long lastSent;
        /** A terminal event was sent and no event that re-queues the job came after it. */
        private boolean terminalEventSent;

        private boolean firstSend = true;
        private @Nullable JobStatus lastStatus;

        private volatile boolean done;
        private volatile JobEventStream.@Nullable Subscription subscription;

        Relay(JobId job, SseEmitter emitter, long lastSent) {
            this.job = job;
            this.emitter = emitter;
            this.lastSent = lastSent;
        }

        void open() {
            emitter.onCompletion(this::stop);
            emitter.onTimeout(this::stop);
            emitter.onError(e -> stop());
            // Subscribe before the first read, so nothing emitted in between is missed
            subscription = events.subscribe(this::onEvent);
            schedule();
        }

        private void onEvent(JobEvent event) {
            if (event.job().equals(job)) {
                schedule();
            }
        }

        private void schedule() {
            if (requests.getAndIncrement() == 0) {
                try {
                    executor.execute(this::drain);
                } catch (RuntimeException e) {
                    // The app is stopping
                    stop();
                }
            }
        }

        private void drain() {
            int handled;
            do {
                handled = requests.get();
                send();
            } while (requests.addAndGet(-handled) != 0);
        }

        private void send() {
            if (done) {
                return;
            }
            try {
                // The status first: a terminal status read here means its event is stored, see the class comment
                Job current = queue.findById(job).orElseThrow();
                for (JobEvent event : events.after(job, lastSent)) {
                    emitter.send(SseEmitter.event()
                            .id(Long.toString(event.sequence()))
                            .name("job-event")
                            .data(JobJson.Event.of(event), MediaType.APPLICATION_JSON));
                    lastSent = event.sequence();
                    if (TERMINAL_EVENTS.contains(event.type())) {
                        terminalEventSent = true;
                    } else if (REQUEUE_EVENTS.contains(event.type())) {
                        // The ending before this belongs to an earlier attempt: a resume, or a requeue at start-up
                        terminalEventSent = false;
                    }
                }
                if (current.status() != lastStatus) {
                    emitter.send(SseEmitter.event().name("job").data(JobJson.of(current), MediaType.APPLICATION_JSON));
                    lastStatus = current.status();
                }
                boolean endedBeforeOpening = firstSend;
                firstSend = false;
                if (current.status().isTerminal() && (endedBeforeOpening || terminalEventSent)) {
                    emitter.send(SseEmitter.event().name("end").data(JobJson.of(current), MediaType.APPLICATION_JSON));
                    stop();
                    emitter.complete();
                }
            } catch (IOException | IllegalStateException e) {
                // The client went away, or the emitter already completed
                log.debug("SSE stream for job {} closed: {}", job, e.getMessage());
                stop();
            } catch (RuntimeException e) {
                log.warn("SSE stream for job {} failed", job, e);
                stop();
                emitter.completeWithError(e);
            }
        }

        private void stop() {
            done = true;
            JobEventStream.Subscription current = subscription;
            if (current != null) {
                subscription = null;
                current.close();
            }
        }
    }
}
