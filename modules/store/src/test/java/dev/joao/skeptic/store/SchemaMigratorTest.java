package dev.joao.skeptic.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class SchemaMigratorTest {

    private static final ModuleSchema ALPHA = new ModuleSchema("alpha", 1);
    private static final ModuleSchema BETA = new ModuleSchema("beta", 2);

    @Test
    void eachModuleKeepsItsOwnHistory() {
        try (TestDatabase db = TestDatabase.create(BETA, ALPHA)) {
            assertThat(tables(db)).contains("alpha_item", "beta_item", "flyway_alpha", "flyway_beta");
            assertThat(appliedVersions(db, "flyway_alpha")).containsExactly("1");
            assertThat(appliedVersions(db, "flyway_beta")).containsExactly("0", "1", "2");
        }
    }

    @Test
    void migratingAgainChangesNothing() {
        try (TestDatabase db = TestDatabase.create(ALPHA, BETA)) {
            SchemaMigrator.migrate(db.dataSource(), List.of(ALPHA, BETA));
            assertThat(appliedVersions(db, "flyway_beta")).containsExactly("0", "1", "2");
        }
    }

    @Test
    void opensWithWalAndForeignKeys() {
        try (TestDatabase db = TestDatabase.create()) {
            assertThat(db.jdbc().sql("PRAGMA journal_mode").query(String.class).single())
                    .isEqualTo("wal");
            assertThat(db.jdbc().sql("PRAGMA foreign_keys").query(Integer.class).single())
                    .isEqualTo(1);
        }
    }

    @Test
    void rejectsModuleNamesThatAreNotIdentifiers() {
        assertThatThrownBy(() -> new ModuleSchema("Jobs", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ModuleSchema("a-b", 1)).isInstanceOf(IllegalArgumentException.class);
    }

    private static List<String> tables(TestDatabase db) {
        return db.jdbc()
                .sql("SELECT name FROM sqlite_master WHERE type = 'table'")
                .query(String.class)
                .list();
    }

    private static List<String> appliedVersions(TestDatabase db, String table) {
        return db.jdbc()
                .sql("SELECT version FROM " + table + " WHERE success = 1 ORDER BY installed_rank")
                .query(String.class)
                .list();
    }
}
