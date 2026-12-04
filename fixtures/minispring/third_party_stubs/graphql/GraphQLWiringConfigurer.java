package io.example.third_party.graphql;

public interface GraphQLWiringConfigurer {
    void updateWiring(TypeRuntimeWiring.Builder builder);
}
