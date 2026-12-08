package dev.joao.skeptic.index;

import dev.joao.skeptic.store.ModuleSchema;

/**
 * The index module's schema. {@code index.db} is its own database (DESIGN §12), opened with
 * {@code SqliteDataSources.open} and migrated with {@code SchemaMigrator.migrate(ds, List.of(IndexModule.SCHEMA))}.
 * Over it, {@link JavaIndexer} writes, {@link SqliteCodeFacts} reads and {@link IndexStore} manages commits.
 */
public final class IndexModule {
    /** The only module in {@code index.db}. */
    public static final ModuleSchema SCHEMA = new ModuleSchema("index", 10);

    private IndexModule() {}
}
