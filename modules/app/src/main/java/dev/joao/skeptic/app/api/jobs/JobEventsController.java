package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobQueue;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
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
 */
@Slf4j
@RestController
public class JobEventsController implements DisposableBean {

    /** A stream that stays open this long is closed. The browser reconnects with {@code Last-Event-ID}. */
    static final Duration STREAM_TIMEOUT = Duration.ofMinutes(30);

    /**
     * The queue sets a terminal status just before it emits the terminal event. Once a terminal status is seen the
     * stream waits this long for that last event before it ends.
     */
    static final Duration END_GRACE = Duration.ofMillis(200);

    private final JobQueue queue;
    private final JobEventStream events;
    private final ScheduledExecutorService executor = Executors.newScheduledThreadPool(
            4, Thread.ofVirtual().name("job-sse-", 0).factory());

    public JobEventsController(JobQueue queue, JobEventStream events) {
        this.queue = queue;
        this.events = events;
    }

    @GetMapping(path = "/api/jobs/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @PathVariable("id") String id,
            @RequestHeader(name = "Last-Event-ID", required = false) @Nullable String last) {
        if (!Ulid.isValid(id) || queue.findById(JobId.of(id)).isEmpty()) {
            throw ApiProblems.notFound("No job " + id);
        }
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT.toMillis());
        Relay relay = new Relay(JobId.of(id), emitter, lastEventId(last));
        relay.open();
        return emitter;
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

    /** One open stream. */
    private final class Relay {
        private final JobId job;
        private final SseEmitter emitter;
        private long lastSent;
        private @Nullable JobStatus lastStatus;
        private boolean ending;
        private boolean done;
        private JobEventStream.@Nullable Subscription subscription;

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
            executor.execute(this::pump);
        }

        private void onEvent(JobEvent event) {
            if (event.job().equals(job)) {
                executor.execute(this::pump);
            }
        }

        private synchronized void pump() {
            if (done) {
                return;
            }
            try {
                for (JobEvent event : events.after(job, lastSent)) {
                    emitter.send(SseEmitter.event()
                            .id(Long.toString(event.sequence()))
                            .name("job-event")
                            .data(JobJson.Event.of(event), MediaType.APPLICATION_JSON));
                    lastSent = event.sequence();
                }
                Job current = queue.findById(job).orElseThrow();
                if (current.status() != lastStatus) {
                    emitter.send(SseEmitter.event().name("job").data(JobJson.of(current), MediaType.APPLICATION_JSON));
                    lastStatus = current.status();
                }
                if (current.status().isTerminal()) {
                    if (!ending) {
                        ending = true;
                        var unused = executor.schedule(this::pump, END_GRACE.toMillis(), TimeUnit.MILLISECONDS);
                        return;
                    }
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

        private synchronized void stop() {
            done = true;
            if (subscription != null) {
                subscription.close();
                subscription = null;
            }
        }
    }
}
