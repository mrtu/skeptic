package io.example.polymon.handlers.graphql;

import io.example.third_party.graphql.TypeRuntimeWiring;
import io.example.polymon.model.ExperimentCompilable;

/**
 * GraphQL handler for Experiment queries and mutations.
 * Example of RuntimeWiring style data fetcher registration.
 */
public class ExperimentHandler {

    private final CommonFetchers fetchers = new CommonFetchers();

    public void updateWiring(TypeRuntimeWiring.Builder query, TypeRuntimeWiring.Builder mutation) {
        // Query fields
        query.dataFetcher("experiment", fetchers.sync(this::getExperiment));
        query.dataFetcher("experiments", fetchers.sync(this::listExperiments));

        // Mutation fields
        mutation.dataFetcher("createExperiment", fetchers.sync(this::createExperiment));
        mutation.dataFetcher("updateExperiment", fetchers.sync(this::updateExperiment));
    }

    public ExperimentCompilable getExperiment(DataFetcherContext ctx) {
        // Stub implementation
        return null;
    }

    public Object listExperiments(DataFetcherContext ctx) {
        // Stub implementation
        return null;
    }

    public ExperimentCompilable createExperiment(DataFetcherContext ctx) {
        // Stub implementation
        return null;
    }

    public ExperimentCompilable updateExperiment(DataFetcherContext ctx) {
        // Stub implementation
        return null;
    }

    // Example of method reference usage (this::m)
    private void helperMethod() {
        // Referenced via this::helperMethod if needed
    }

    // Builders held in variables and passed to a helper: updateWiring names no type itself
    public io.example.third_party.graphql.RuntimeWiring configure() {
        TypeRuntimeWiring.Builder query = TypeRuntimeWiring.newTypeWiring("Query");
        TypeRuntimeWiring.Builder mutation = TypeRuntimeWiring.newTypeWiring("Mutation");
        updateWiring(query, mutation);
        return io.example.third_party.graphql.RuntimeWiring.newRuntimeWiring().type(query).type(mutation).build();
    }
}
