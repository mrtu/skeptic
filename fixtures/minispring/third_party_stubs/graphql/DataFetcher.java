package io.example.third_party.graphql;

public interface DataFetcher<T> {
    T get(Object environment);
}
