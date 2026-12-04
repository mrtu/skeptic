package io.example.polymon.generics;

import java.util.List;
import java.util.Optional;

/**
 * Generic repository pattern example.
 * Shows generics, nested types, and type bounds.
 */
public class GenericRepository<T extends Entity> {

    public Optional<T> findById(long id) {
        // Stub implementation
        return Optional.empty();
    }

    public List<T> findAll() {
        // Stub implementation
        return List.of();
    }

    public <R extends T> R save(R entity) {
        // Generic method with type bound
        return entity;
    }

    public void delete(T entity) {
        // Stub
    }

    // Nested generic class
    public static class QueryBuilder<E extends Entity> {
        private final Class<E> entityClass;

        public QueryBuilder(Class<E> entityClass) {
            this.entityClass = entityClass;
        }

        public QueryBuilder<E> where(String field, Object value) {
            return this;
        }

        public List<E> execute() {
            return List.of();
        }

        // Nested inner class
        public class ResultIterator {
            private int position = 0;

            public boolean hasNext() {
                return false;
            }

            public E next() {
                return null;
            }
        }
    }
}

interface Entity {
    long getId();
}
