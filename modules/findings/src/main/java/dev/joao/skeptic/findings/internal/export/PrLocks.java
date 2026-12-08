package dev.joao.skeptic.findings.internal.export;

import dev.joao.skeptic.core.model.PrNumber;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

/** One lock per PR, held in this process for the whole of an export. Not final, so a test can watch who waits. */
public class PrLocks {
    private final ConcurrentMap<PrNumber, ReentrantLock> locks = new ConcurrentHashMap<>();

    /** A held lock, released by {@link #close()}. */
    public interface Held extends AutoCloseable {
        @Override
        void close();
    }

    /** Blocks until the PR's lock is free, then holds it. */
    public Held lock(PrNumber pr) {
        ReentrantLock lock = locks.computeIfAbsent(pr, unused -> new ReentrantLock());
        lock.lock();
        return lock::unlock;
    }
}
