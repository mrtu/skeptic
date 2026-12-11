package io.example.polymon.lifecycle;

import io.example.third_party.spring.InitializingBean;
import io.example.third_party.spring.SmartLifecycle;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Lifecycle by interface rather than annotation, with work handed to an executor. */
public class CacheWarmer implements InitializingBean, SmartLifecycle {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private boolean running;

    @Override
    public void afterPropertiesSet() {
        executor.submit(this::warm);
    }

    @Override
    public void start() {
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        executor.shutdown();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void warm() {
        // Stub
    }
}
