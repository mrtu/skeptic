package dev.joao.skeptic.index.internal;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The peak heap in use during a step, sampled every {@value #INTERVAL_MS} ms on a daemon thread. Unlike S1's sum of
 * the pools' individual peaks, which can exceed the maximum heap because pools peak at different moments, this never
 * exceeds {@code -Xmx}. It includes garbage not yet collected, and any other work in the same JVM.
 */
public final class HeapPeak implements AutoCloseable {

    static final long INTERVAL_MS = 20;

    private final MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
    private final AtomicLong peak = new AtomicLong();
    private final Thread sampler;

    private HeapPeak() {
        sample();
        sampler = Thread.ofPlatform().daemon().name("heap-peak").unstarted(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    sample();
                    Thread.sleep(INTERVAL_MS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        sampler.start();
    }

    public static HeapPeak start() {
        return new HeapPeak();
    }

    /** The highest heap use seen so far, including now. */
    public long peakBytes() {
        sample();
        return peak.get();
    }

    @Override
    public void close() {
        sampler.interrupt();
    }

    private void sample() {
        long used = memory.getHeapMemoryUsage().getUsed();
        peak.accumulateAndGet(used, Math::max);
    }
}
