package dev.joao.skeptic.store;

import java.util.Comparator;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

/** Applies each module's migrations to one database, in {@link ModuleSchema#order()} order. */
public final class SchemaMigrator {

    private SchemaMigrator() {}

    public static void migrate(DataSource dataSource, List<ModuleSchema> schemas) {
        schemas.stream()
                .sorted(Comparator.comparingInt(ModuleSchema::order).thenComparing(ModuleSchema::module))
                .forEach(schema -> Flyway.configure()
                        .dataSource(dataSource)
                        .locations(schema.location())
                        .table(schema.historyTable())
                        // Other modules' tables make the schema non-empty. A baseline at version 0 lets this
                        // module's own V1 onwards still apply.
                        .baselineOnMigrate(true)
                        .baselineVersion("0")
                        .failOnMissingLocations(false)
                        .load()
                        .migrate());
    }
}
