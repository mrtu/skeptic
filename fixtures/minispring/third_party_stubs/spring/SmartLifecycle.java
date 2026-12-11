package io.example.third_party.spring;

/** Stub for Spring's SmartLifecycle. */
public interface SmartLifecycle {
    void start();

    void stop();

    boolean isRunning();
}
