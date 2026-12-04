package io.example.polymon.background;

import io.example.third_party.spring.Scheduled;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Background tasks and scheduling examples.
 * Shows @Scheduled, executor lambdas, new Thread, and method references.
 */
public class ScheduledTasks {
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);

    public void start() {
        // Schedule with lambda
        scheduler.scheduleAtFixedRate(() -> {
            System.out.println("Executor task running");
            processQueue();
        }, 0, 1, TimeUnit.MINUTES);

        // Thread creation with lambda
        new Thread(() -> {
            System.out.println("Background thread running");
            monitorSystem();
        }).start();

        // Method reference (this::m)
        scheduler.schedule(this::cleanup, 5, TimeUnit.MINUTES);
    }

    // Spring @Scheduled annotation
    @Scheduled(fixedRate = 60000)
    public void scheduledCleanup() {
        System.out.println("Scheduled cleanup running");
        cleanup();
    }

    @Scheduled(cron = "0 0 * * * *")
    public void hourlyTask() {
        System.out.println("Hourly task running");
    }

    private void cleanup() {
        System.out.println("Cleanup running");
    }

    private void processQueue() {
        // Stub
    }

    private void monitorSystem() {
        // Stub
    }
}
