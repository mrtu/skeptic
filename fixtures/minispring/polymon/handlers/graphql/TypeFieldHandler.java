package io.example.polymon.handlers.graphql;

import io.example.third_party.graphql.TypeRuntimeWiring;
import io.example.polymon.model.ExperimentCompilable;

/**
 * GraphQL type field handler with factory fetcher example.
 * Shows how fields can be bound through a factory method.
 */
public class TypeFieldHandler {

    private final CommonFetchers fetchers = new CommonFetchers();

    public void updateExperimentType(TypeRuntimeWiring.Builder experimentType) {
        // Regular field
        experimentType.dataFetcher("name", fetchers.sync(this::getName));

        // Factory fetcher - all fields bound through the factory
        experimentType.dataFetcher("org", fetchers.org(ExperimentCompilable.class));
        experimentType.dataFetcher("owner", fetchers.org(ExperimentCompilable.class));
    }

    private String getName(DataFetcherContext ctx) {
        return "experiment-name";
    }

    // The helper's parameter is the builder this call passes
    public TypeRuntimeWiring.Builder experimentWiring() {
        TypeRuntimeWiring.Builder experiment = TypeRuntimeWiring.newTypeWiring("Experiment");
        updateExperimentType(experiment);
        return experiment;
    }
}
