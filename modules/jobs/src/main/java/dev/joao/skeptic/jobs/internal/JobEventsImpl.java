package dev.joao.skeptic.jobs.internal;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.jobs.JobEventStream;
import java.time.Clock;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Job events implementation: writes to the database, fans out to listeners, and sets the job id in the SLF4J MDC.
 */
public final class JobEventsImpl implements JobEventStream {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final List<JobEventListener> listeners = new CopyOnWriteArrayList<>();

    public JobEventsImpl(DataSource dataSource, Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.clock = clock;
    }

    @Override
    public synchronized JobEvent emit(JobId job, String type, String summary, OptionalLong traceOffset) {
        long sequence = jdbc.sql("""
                        SELECT COALESCE(MAX(sequence), 0) + 1
                        FROM job_event
                        WHERE job_id = ?
                        """).param(job.value()).query(Long.class).single();

        JobEvent event = new JobEvent(job, sequence, clock.instant(), type, summary, traceOffset);

        jdbc.sql("""
                        INSERT INTO job_event (job_id, sequence, at, type, summary, trace_offset)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)
                .param(job.value())
                .param(sequence)
                .param(event.at().toString())
                .param(type)
                .param(summary)
                .param(traceOffset.isPresent() ? Long.valueOf(traceOffset.getAsLong()) : null)
                .update();

        for (JobEventListener listener : listeners) {
            try {
                listener.onEvent(event);
            } catch (RuntimeException e) {
                LoggerFactory.getLogger(JobEventsImpl.class).warn("Job event listener failed", e);
            }
        }
        return event;
    }

    @Override
    public List<JobEvent> after(JobId job, long afterSequence) {
        return jdbc.sql("""
                        SELECT sequence, at, type, summary, trace_offset
                        FROM job_event
                        WHERE job_id = ? AND sequence > ?
                        ORDER BY sequence
                        """)
                .param(job.value())
                .param(afterSequence)
                .query((rs, row) -> {
                    long offset = rs.getLong("trace_offset");
                    OptionalLong traceOffset = rs.wasNull() ? OptionalLong.empty() : OptionalLong.of(offset);
                    return new JobEvent(
                            job,
                            rs.getLong("sequence"),
                            java.time.Instant.parse(rs.getString("at")),
                            rs.getString("type"),
                            rs.getString("summary"),
                            traceOffset);
                })
                .list();
    }

    @Override
    public Subscription subscribe(java.util.function.Consumer<JobEvent> listener) {
        JobEventListener adapter = listener::accept;
        listeners.add(adapter);
        return () -> listeners.remove(adapter);
    }

    /**
     * Add a listener for job events. Used for SSE in the app module.
     */
    public void addListener(JobEventListener listener) {
        listeners.add(listener);
    }

    /**
     * Remove a listener.
     */
    public void removeListener(JobEventListener listener) {
        listeners.remove(listener);
    }

    /**
     * Set the job id in the SLF4J MDC for the current thread. Cleared by {@link #clearMdc()}.
     */
    public static void setMdc(JobId job) {
        MDC.put("job", job.value());
    }

    /**
     * Clear the job id from the SLF4J MDC.
     */
    public static void clearMdc() {
        MDC.remove("job");
    }

    /** Listener for job events, for SSE. */
    public interface JobEventListener {
        void onEvent(JobEvent event);
    }
}
