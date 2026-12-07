package dev.joao.skeptic.jobs.internal;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.jobs.JobEventStream;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Job events implementation: writes to the database, fans out to listeners once committed, and sets the job id in
 * the SLF4J MDC.
 *
 * <p>The sequence number is assigned inside the insert, so two threads emitting for one job never take the same
 * number, and nothing here holds a lock while it waits for the database connection. An emit inside a caller's
 * transaction joins it, and listeners hear of the event after that transaction commits.
 */
public final class JobEventsImpl implements JobEventStream {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final List<JobEventListener> listeners = new CopyOnWriteArrayList<>();

    public JobEventsImpl(DataSource dataSource, Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.clock = clock;
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Override
    public JobEvent emit(JobId job, String type, String summary, OptionalLong traceOffset) {
        Instant at = clock.instant();
        boolean[] notifyNow = {false};
        JobEvent event = transactions.execute(status -> {
            jdbc.sql("""
                            INSERT INTO job_event (job_id, sequence, at, type, summary, trace_offset)
                            SELECT ?, COALESCE(MAX(sequence), 0) + 1, ?, ?, ?, ?
                            FROM job_event
                            WHERE job_id = ?
                            """)
                    .param(job.value())
                    .param(at.toString())
                    .param(type)
                    .param(summary)
                    .param(traceOffset.isPresent() ? Long.valueOf(traceOffset.getAsLong()) : null)
                    .param(job.value())
                    .update();
            long sequence = jdbc.sql("SELECT MAX(sequence) FROM job_event WHERE job_id = ?")
                    .param(job.value())
                    .query(Long.class)
                    .single();
            JobEvent emitted = new JobEvent(job, sequence, at, type, summary, traceOffset);
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        notifyListeners(emitted);
                    }
                });
            } else {
                notifyNow[0] = true;
            }
            return emitted;
        });
        if (event == null) {
            throw new IllegalStateException("job event not stored");
        }
        if (notifyNow[0]) {
            notifyListeners(event);
        }
        return event;
    }

    private void notifyListeners(JobEvent event) {
        for (JobEventListener listener : listeners) {
            try {
                listener.onEvent(event);
            } catch (RuntimeException e) {
                LoggerFactory.getLogger(JobEventsImpl.class).warn("Job event listener failed", e);
            }
        }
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
                .query((rs, row) -> event(job, rs))
                .list();
    }

    @Override
    public List<JobEvent> latest(JobId job, int limit) {
        if (limit < 1) {
            return List.of();
        }
        List<JobEvent> newestFirst = jdbc.sql("""
                        SELECT sequence, at, type, summary, trace_offset
                        FROM job_event
                        WHERE job_id = ?
                        ORDER BY sequence DESC
                        LIMIT ?
                        """)
                .param(job.value())
                .param(limit)
                .query((rs, row) -> event(job, rs))
                .list();
        return newestFirst.reversed();
    }

    private static JobEvent event(JobId job, ResultSet rs) throws SQLException {
        long offset = rs.getLong("trace_offset");
        OptionalLong traceOffset = rs.wasNull() ? OptionalLong.empty() : OptionalLong.of(offset);
        return new JobEvent(
                job,
                rs.getLong("sequence"),
                Instant.parse(rs.getString("at")),
                rs.getString("type"),
                rs.getString("summary"),
                traceOffset);
    }

    @Override
    public Subscription subscribe(Consumer<JobEvent> listener) {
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
