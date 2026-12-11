package io.example.third_party.graphql;

import java.util.function.Consumer;
import java.util.function.UnaryOperator;

public class TypeRuntimeWiring {
    public static Builder newTypeWiring(String typeName) {
        return new Builder();
    }

    public static TypeRuntimeWiring newTypeWiring(String typeName, UnaryOperator<Builder> builderFunction) {
        return builderFunction.apply(new Builder()).build();
    }

    public static class Builder {
        public <T> Builder dataFetcher(String fieldName, DataFetcher<T> fetcher) {
            return this;
        }

        public Builder type(String typeName, Consumer<TypeWiring> config) {
            return this;
        }

        public TypeRuntimeWiring build() {
            return new TypeRuntimeWiring();
        }
    }

    public static class TypeWiring {
        public <T> TypeWiring dataFetcher(String fieldName, DataFetcher<T> fetcher) {
            return this;
        }
    }
}
