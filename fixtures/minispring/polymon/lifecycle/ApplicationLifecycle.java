package io.example.polymon.lifecycle;

public class ApplicationLifecycle {

    // Lifecycle callback
    public void init() {
        System.out.println("Application initializing");
    }

    public void destroy() {
        System.out.println("Application shutting down");
    }
}
