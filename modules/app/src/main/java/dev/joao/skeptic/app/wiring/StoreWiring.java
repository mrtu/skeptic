package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.store.ModuleSchema;
import dev.joao.skeptic.store.SchemaMigrator;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Migrates {@code skeptic.db}. Each module that owns tables contributes a {@link ModuleSchema} bean from its own
 * wiring class. Repositories depend on {@link MigratedSchema}, so they never see an unmigrated database.
 */
@Configuration(proxyBeanMethods = false)
public class StoreWiring {

    /** Marker that the schema of every module is up to date. */
    public record MigratedSchema(List<ModuleSchema> schemas) {}

    @Bean
    MigratedSchema migratedSchema(DataSource dataSource, ObjectProvider<ModuleSchema> schemas) {
        List<ModuleSchema> all = schemas.orderedStream().toList();
        SchemaMigrator.migrate(dataSource, all);
        return new MigratedSchema(all);
    }
}
