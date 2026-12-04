package io.example.polymon.interfaces;

import io.example.polymon.model.ExperimentCompilable;

public class DatabaseDataSource implements DataSource<ExperimentCompilable> {
    @Override
    public ExperimentCompilable load(long id) {
        return null;
    }

    @Override
    public void save(ExperimentCompilable entity) {
        // Save to database
    }
}
