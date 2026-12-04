package io.example.polymon.handlers.graphql;

import io.example.polymon.model.Experiment;
import io.example.third_party.graphql.GraphQLWiringConfigurer;
import io.example.third_party.graphql.TypeRuntimeWiring;
import io.example.third_party.graphql.DataFetcher;

public class ExperimentHandler implements GraphQLWiringConfigurer {
    private final CommonFetchers commonFetchers;

    public ExperimentHandler(CommonFetchers commonFetchers) {
        this.commonFetchers = commonFetchers;
    }

    @Override
    public void updateWiring(TypeRuntimeWiring.Builder builder) {
        builder.type("Query", typeWiring -> typeWiring
            .dataFetcher("experiment", sync(this::getExperiment))
            .dataFetcher("experiments", sync(this::listExperiments))
        );

        builder.type("Mutation", typeWiring -> typeWiring
            .dataFetcher("createExperiment", sync(this::createExperiment))
        );

        builder.type("Experiment", typeWiring -> typeWiring
            .dataFetcher("organization", sync(commonFetchers.org(Experiment.class)))
        );
    }

    private Experiment getExperiment(DataFetcherContext ctx) {
        return null;
    }

    private List<Experiment> listExperiments(DataFetcherContext ctx) {
        return List.of();
    }

    private Experiment createExperiment(DataFetcherContext ctx) {
        return null;
    }

    private <T> DataFetcher<T> sync(DataFetcherFunction<T> fn) {
        return new SyncDataFetcher<>(fn);
    }
}
