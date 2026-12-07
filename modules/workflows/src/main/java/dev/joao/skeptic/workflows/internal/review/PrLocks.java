package dev.joao.skeptic.workflows.internal.review;

import dev.joao.skeptic.core.model.PrNumber;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The per-PR writer lock of review jobs (DESIGN §5.3), held from reading the review file at job start to promotion.
 * The queue also serialises {@code review} and {@code export} jobs per PR, this lock makes the handler safe on its
 * own when it is called from more than one thread.
 */
public final class PrLocks {
    private final Map<PrNumber, ReentrantLock> locks = new ConcurrentHashMap<>();

    public ReentrantLock of(PrNumber pr) {
        return locks.computeIfAbsent(pr, k -> new ReentrantLock(true));
    }
}
