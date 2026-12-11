package io.example.polymon.handlers.graphql;

import io.example.third_party.graphql.RuntimeWiring;
import io.example.third_party.graphql.TypeRuntimeWiring;

/**
 * Wiring the way S6 found netspring hard to read: builders held in variables and fields, chained, and configured
 * in a lambda. adminStats is not in the schema, on purpose.
 */
public class AdminWiring {
    private static final String MUTATION = "Mutation";

    private final CommonFetchers fetchers = new CommonFetchers();

    // A field assigned once
    private final TypeRuntimeWiring.Builder admin = TypeRuntimeWiring.newTypeWiring(MUTATION);

    public RuntimeWiring wiring() {
        // A chained builder held in a variable
        TypeRuntimeWiring.Builder query = TypeRuntimeWiring.newTypeWiring("Query")
                .dataFetcher("auditLog", fetchers.sync(this::auditLog))
                .dataFetcher("adminStats", fetchers.async(this::adminStats));
        admin.dataFetcher("purgeExperiments", fetchers.sync(this::purgeExperiments));

        // A builder held in a local variable
        TypeRuntimeWiring.Builder org = TypeRuntimeWiring.newTypeWiring("Org");
        org.dataFetcher("experiments", fetchers.sync(this::orgExperiments));

        return RuntimeWiring.newRuntimeWiring()
                .type(query)
                .type(admin)
                .type(org)
                .type("Experiment", experiment -> experiment.dataFetcher("audit", env -> auditLog(null)))
                .build();
    }

    private Object auditLog(DataFetcherContext ctx) {
        return null;
    }

    private Object adminStats(DataFetcherContext ctx) {
        return null;
    }

    private Object purgeExperiments(DataFetcherContext ctx) {
        return null;
    }

    private Object orgExperiments(DataFetcherContext ctx) {
        return null;
    }
}
