package io.example.polymon.interfaces;

public interface DataSource<T> {
    T load(long id);
    void save(T entity);
}
