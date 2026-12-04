package io.example.polymon.model;

import io.example.third_party.immutables.Value;

@Value.Immutable
public interface Experiment {
    long getId();
    String getName();
    String getDescription();

    // Reference to generated type
    static ImmutableExperiment.Builder builder() {
        return ImmutableExperiment.builder();
    }
}
