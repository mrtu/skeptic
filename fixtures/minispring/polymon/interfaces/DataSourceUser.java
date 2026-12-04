package io.example.polymon.interfaces;

import io.example.polymon.model.ExperimentCompilable;

public class DataSourceUser {
    // Interface dispatch - calls through interface with two implementations
    public void useDataSource(DataSource<ExperimentCompilable> dataSource, long id) {
        ExperimentCompilable exp = dataSource.load(id);  // Dispatch to either Database or Cache implementation
        dataSource.save(exp);
    }
}
