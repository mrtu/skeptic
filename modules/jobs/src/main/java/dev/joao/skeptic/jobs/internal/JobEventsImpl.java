package dev.joao.skeptic.jobs.internal;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.jobs.JobEventStream;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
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
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Job events implementation: writes to the database, fans out to listeners once committed, and sets the job id in
 * the SLF4J MDC.
 *
 * <p>The sequence number is assigned inside the insert, so two threads emitting for one job never take the same
 * number, and nothing here holds a lock while it waits for the database connection. An emit inside a caller's
 * transaction joins it, and listeners hear of the event after that transaction commits.
 */
public final class JobEventsImpl implements JobEventStream {

    /** The most bytes of JSON a detail takes, as the {@code job_event.detail} check has it. */
    public static final int MAX_DETAIL_BYTES = 2048;

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_LONG_FOR_INTS)
            .build();
    private static final TypeReference<LinkedHashMap<String, Object>> DETAIL = new TypeReference<>() {};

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
        return emit(job, type, summary, Optional.empty(), traceOffset);
    }

    @Override
    public JobEvent emit(
            JobId job, String type, String summary, Optional<Map<String, Object>> detail, OptionalLong traceOffset) {
        Optional<Map<String, Object>> checked = detail.map(JobEvent::checkedDetail);
        Optional<String> json = checked.map(JobEventsImpl::detailJson);
        Instant at = clock.instant();
        boolean[] notifyNow = {false};
        JobEvent event = transactions.execute(status -> {
            jdbc.sql("""
                            INSERT INTO job_event (job_id, sequence, at, type, summary, trace_offset, detail)
                            SELECT ?, COALESCE(MAX(sequence), 0) + 1, ?, ?, ?, ?, ?
                            FROM job_event
                            WHERE job_id = ?
                            """)
                    .param(job.value())
                    .param(at.toString())
                    .param(type)
                    .param(summary)
                    .param(traceOffset.isPresent() ? Long.valueOf(traceOffset.getAsLong()) : null)
                    .param(json.orElse(null))
                    .param(job.value())
                    .update();
            long sequence = jdbc.sql("SELECT MAX(sequence) FROM job_event WHERE job_id = ?")
                    .param(job.value())
                    .query(Long.class)
                    .single();
            JobEvent emitted = new JobEvent(job, sequence, at, type, summary, traceOffset, checked);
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
                        SELECT sequence, at, type, summary, trace_offset, detail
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
                        SELECT sequence, at, type, summary, trace_offset, detail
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

    @Override
    public List<JobEvent> ofTypes(JobId job, Set<String> types, int limit) {
        if (limit < 1 || types.isEmpty()) {
            return List.of();
        }
        List<String> sorted = new ArrayList<>(new TreeSet<>(types));
        List<Object> params = new ArrayList<>();
        params.add(job.value());
        params.addAll(sorted);
        params.add(limit);
        List<JobEvent> newestFirst = jdbc.sql("""
                        SELECT sequence, at, type, summary, trace_offset, detail
                        FROM job_event
                        WHERE job_id = ? AND type IN (%s)
                        ORDER BY sequence DESC
                        LIMIT ?
                        """.formatted(placeholders(sorted.size())))
                .params(params)
                .query((rs, row) -> event(job, rs))
                .list();
        return newestFirst.reversed();
    }

    @Override
    public int prune(Instant endedBefore, Set<String> keep) {
        List<Object> params = new ArrayList<>();
        params.add(endedBefore.toString());
        List<String> kept = new ArrayList<>(new TreeSet<>(keep));
        params.addAll(kept);
        String notKept = kept.isEmpty() ? "" : " AND type NOT IN (" + placeholders(kept.size()) + ")";
        return jdbc.sql("DELETE FROM job_event WHERE job_id IN (SELECT id FROM job WHERE finished_at IS NOT NULL"
                        + " AND finished_at < ?)" + notKept)
                .params(params)
                .update();
    }

    /** At most this many jobs go in one query, well below SQLite's limit on parameters. */
    static final int JOBS_PER_QUERY = 400;

    @Override
    public Map<JobId, List<JobEvent>> ofTypes(Collection<JobId> jobs, Set<String> types) {
        Map<JobId, List<JobEvent>> found = new LinkedHashMap<>();
        if (types.isEmpty()) {
            return found;
        }
        List<String> sortedTypes = new ArrayList<>(new TreeSet<>(types));
        List<JobId> all = List.copyOf(new LinkedHashSet<>(jobs));
        for (int from = 0; from < all.size(); from += JOBS_PER_QUERY) {
            List<JobId> batch = all.subList(from, Math.min(all.size(), from + JOBS_PER_QUERY));
            List<Object> params = new ArrayList<>();
            batch.forEach(j -> params.add(j.value()));
            params.addAll(sortedTypes);
            jdbc.sql("""
                            SELECT job_id, sequence, at, type, summary, trace_offset, detail
                            FROM job_event
                            WHERE job_id IN (%s) AND type IN (%s)
                            ORDER BY job_id, sequence
                            """.formatted(placeholders(batch.size()), placeholders(sortedTypes.size())))
                    .params(params)
                    .query((rs, row) -> event(JobId.of(rs.getString("job_id")), rs))
                    .list()
                    .forEach(e -> found.computeIfAbsent(e.job(), k -> new ArrayList<>())
                            .add(e));
        }
        Map<JobId, List<JobEvent>> ordered = new LinkedHashMap<>();
        for (JobId job : all) {
            List<JobEvent> events = found.get(job);
            if (events != null) {
                ordered.put(job, List.copyOf(events));
            }
        }
        return ordered;
    }

    private static String placeholders(int n) {
        return String.join(", ", Collections.nCopies(n, "?"));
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
                traceOffset,
                Optional.ofNullable(rs.getString("detail")).flatMap(JobEventsImpl::detail));
    }

    /** The detail as stored: compact JSON of at most {@link #MAX_DETAIL_BYTES} bytes of UTF-8. */
    static String detailJson(Map<String, Object> detail) {
        String json = JSON.writeValueAsString(detail);
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_DETAIL_BYTES) {
            throw new IllegalArgumentException(
                    "an event detail is " + bytes + " bytes of JSON, more than " + MAX_DETAIL_BYTES);
        }
        return json;
    }

    /** A stored detail. One that is not a JSON object of plain values is dropped, the event is kept. */
    static Optional<Map<String, Object>> detail(String json) {
        try {
            Map<String, Object> read = JSON.readValue(json, DETAIL);
            return Optional.of(JobEvent.checkedDetail(read));
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(JobEventsImpl.class).warn("Dropped a stored job event detail: {}", e.getMessage());
            return Optional.empty();
        }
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
