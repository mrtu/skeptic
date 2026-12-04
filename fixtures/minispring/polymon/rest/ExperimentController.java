package io.example.polymon.rest;

import io.example.third_party.spring.RestController;
import io.example.third_party.spring.GetMapping;
import io.example.third_party.spring.PostMapping;
import io.example.third_party.spring.PathVariable;
import io.example.third_party.spring.RequestBody;
import io.example.polymon.model.ExperimentCompilable;

/**
 * REST controller for Experiment CRUD operations.
 * Example of @RestController with various HTTP method mappings.
 */
@RestController
public class ExperimentController {

    @GetMapping("/api/experiments/{id}")
    public ExperimentCompilable getExperiment(@PathVariable long id) {
        // Stub implementation
        return null;
    }

    @GetMapping("/api/experiments")
    public Object listExperiments() {
        // Stub implementation
        return null;
    }

    @PostMapping("/api/experiments")
    public ExperimentCompilable createExperiment(@RequestBody ExperimentCompilable experiment) {
        // Stub implementation
        return null;
    }

    @PostMapping("/api/experiments/{id}")
    public ExperimentCompilable updateExperiment(@PathVariable long id, @RequestBody ExperimentCompilable experiment) {
        // Stub implementation
        return null;
    }

    // Example of overloaded methods
    public ExperimentCompilable getExperiment(String name) {
        return null;
    }

    public ExperimentCompilable getExperiment(long id, boolean includeArchived) {
        return null;
    }
}
