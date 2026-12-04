package io.example.polymon.lifecycle;

import io.example.third_party.spring.PostConstruct;
import io.example.third_party.spring.PreDestroy;

/**
 * Application lifecycle hooks.
 * Example of @PostConstruct and @PreDestroy annotations.
 */
public class ApplicationLifecycle {

    @PostConstruct
    public void init() {
        System.out.println("Application initializing");
        setupResources();
    }

    @PreDestroy
    public void destroy() {
        System.out.println("Application shutting down");
        cleanupResources();
    }

    private void setupResources() {
        // Stub
    }

    private void cleanupResources() {
        // Stub
    }
}
