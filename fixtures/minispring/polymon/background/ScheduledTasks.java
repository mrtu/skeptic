package io.example.polymon.background;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class ScheduledTasks {
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);

    public void start() {
        // Schedule with lambda
        scheduler.scheduleAtFixedRate(() -> {
            System.out.println("Scheduled task running");
        }, 0, 1, TimeUnit.MINUTES);

        // Thread creation
        new Thread(() -> {
            System.out.println("Background thread running");
        }).start();

        // Method reference
        scheduler.schedule(this::cleanup, 5, TimeUnit.MINUTES);
    }

    private void cleanup() {
        System.out.println("Cleanup running");
    }
}
