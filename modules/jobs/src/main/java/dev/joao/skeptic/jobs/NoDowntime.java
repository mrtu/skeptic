package dev.joao.skeptic.jobs;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/** {@link Downtime#none()}: always awake, never offline. Its monotonic source counts from zero. */
enum NoDowntime implements Downtime {
    INSTANCE;

    /** Long enough to pass every wait for an awake machine. */
    private static final Duration FOREVER = Duration.ofDays(365);

    @Override
    public Optional<Sleep> check() {
        return Optional.empty();
    }

    @Override
    public Duration awakeFor() {
        return FOREVER;
    }

    @Override
    public Duration sleptSoFar() {
        return Duration.ZERO;
    }

    @Override
    public long nanos() {
        return System.nanoTime();
    }

    @Override
    public void networkLost(String where, String detail) {}

    @Override
    public boolean networkDown() {
        return false;
    }

    @Override
    public void onSleep(Consumer<Sleep> listener) {}

    @Override
    public List<SystemEvent> recent(int limit) {
        return List.of();
    }
}
