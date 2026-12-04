package io.example.opal.migrations;

import io.example.third_party.flyway.BaseJavaMigration;
import io.example.third_party.flyway.Context;

public class V001__CreateExperimentsTable extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        // Migration logic
        try (var statement = context.getConnection().createStatement()) {
            statement.execute("CREATE TABLE experiments (id BIGINT PRIMARY KEY, name VARCHAR(255))");
        }
    }
}
