package io.example.third_party.graphql;

import java.util.function.UnaryOperator;

/** Stub for graphql-java's RuntimeWiring. */
public class RuntimeWiring {
    public static Builder newRuntimeWiring() {
        return new Builder();
    }

    public static class Builder {
        public Builder type(TypeRuntimeWiring.Builder typeWiring) {
            return this;
        }

        public Builder type(String typeName, UnaryOperator<TypeRuntimeWiring.Builder> builderFunction) {
            builderFunction.apply(new TypeRuntimeWiring.Builder());
            return this;
        }

        public RuntimeWiring build() {
            return new RuntimeWiring();
        }
    }
}
