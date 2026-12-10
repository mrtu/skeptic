package dev.joao.skeptic.jobs.internal;

import dev.joao.skeptic.jobs.Downtime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@link Downtime} over a wall {@link Clock} and a monotonic source, recording system events in {@code system_event}
 * when given a data source. Thread-safe: checks are serialised.
 */
public final class DowntimeImpl implements Downtime {
    /** A network loss's detail is cut to this many characters. */
    static final int MAX_DETAIL = 500;

    private static final Logger log = LoggerFactory.getLogger(DowntimeImpl.class);

    private final Clock clock;
    private final LongSupplier nanos;
    private final Optional<JdbcClient> jdbc;
    private final List<Consumer<Sleep>> listeners = new CopyOnWriteArrayList<>();

    private Instant lastWall;
    private long lastNanos;
    /** The monotonic reading of the last wake: a minute before the start until a sleep is found. */
    private long wakeNanos;

    private long sleptNanos;
    private OptionalLong networkLostNanos = OptionalLong.empty();

    public DowntimeImpl(Clock clock, LongSupplier nanos, Optional<DataSource> dataSource) {
        this.clock = clock;
        this.nanos = nanos;
        this.jdbc = dataSource.map(JdbcClient::create);
        this.lastWall = clock.instant();
        this.lastNanos = nanos.getAsLong();
        this.wakeNanos = lastNanos - MIN_AWAKE.toNanos();
    }

    @Override
    public Optional<Sleep> check() {
        Optional<Sleep> found;
        synchronized (this) {
            Instant wall = clock.instant();
            long now = nanos.getAsLong();
            Duration gap = Duration.between(lastWall, wall).minusNanos(now - lastNanos);
            lastWall = wall;
            lastNanos = now;
            if (gap.compareTo(SLEEP_THRESHOLD) <= 0) {
                // Load, drift, or a wall clock set back: no sleep, and the next check compares with this one
                return Optional.empty();
            }
            found = Optional.of(new Sleep(wall.minus(gap), wall));
            sleptNanos += gap.toNanos();
            wakeNanos = now;
        }
        Sleep sleep = found.get();
        log.info("The Mac slept {} min, from {} to {}", sleep.length().toMinutes(), sleep.from(), sleep.to());
        record(SLEEP, sleep.from(), Optional.of(sleep.to()), "");
        for (Consumer<Sleep> listener : listeners) {
            try {
                listener.accept(sleep);
            } catch (RuntimeException e) {
                log.warn("A sleep listener failed", e);
            }
        }
        return found;
    }

    @Override
    public Duration awakeFor() {
        check();
        synchronized (this) {
            return Duration.ofNanos(lastNanos - wakeNanos);
        }
    }

    @Override
    public Duration sleptSoFar() {
        check();
        synchronized (this) {
            return Duration.ofNanos(sleptNanos);
        }
    }

    @Override
    public long nanos() {
        return nanos.getAsLong();
    }

    @Override
    public void networkLost(String where, String detail) {
        check();
        Instant at;
        synchronized (this) {
            networkLostNanos = OptionalLong.of(lastNanos);
            at = lastWall;
        }
        String text = where + ": " + detail;
        log.warn("Network lost: {}", text);
        record(NETWORK_LOST, at, Optional.empty(), text.length() <= MAX_DETAIL ? text : text.substring(0, MAX_DETAIL));
    }

    @Override
    public boolean networkDown() {
        check();
        synchronized (this) {
            if (networkLostNanos.isEmpty()) {
                return false;
            }
            long lost = networkLostNanos.getAsLong();
            return lost - wakeNanos > 0 && lastNanos - lost < NETWORK_RETRY.toNanos();
        }
    }

    @Override
    public void onSleep(Consumer<Sleep> listener) {
        listeners.add(listener);
    }

    @Override
    public List<SystemEvent> recent(int limit) {
        if (jdbc.isEmpty() || limit < 1) {
            return List.of();
        }
        return jdbc.get()
                .sql("SELECT kind, started_at, ended_at, detail FROM system_event ORDER BY id DESC LIMIT ?")
                .param(limit)
                .query((rs, row) -> new SystemEvent(
                        rs.getString("kind"),
                        Instant.parse(rs.getString("started_at")),
                        Optional.ofNullable(rs.getString("ended_at")).map(Instant::parse),
                        rs.getString("detail")))
                .list();
    }

    private void record(String kind, Instant from, Optional<Instant> to, String detail) {
        if (jdbc.isEmpty()) {
            return;
        }
        try {
            jdbc.get()
                    .sql("INSERT INTO system_event (kind, started_at, ended_at, detail) VALUES (?, ?, ?, ?)")
                    .param(kind)
                    .param(from.toString())
                    .param(to.map(Instant::toString).orElse(null))
                    .param(detail)
                    .update();
        } catch (RuntimeException e) {
            // A store busy or gone must not stop the detection
            log.warn("Could not record the system event {} at {}", kind, from, e);
        }
    }
}
