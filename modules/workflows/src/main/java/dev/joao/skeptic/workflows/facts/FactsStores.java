package dev.joao.skeptic.workflows.facts;

import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.workflows.internal.facts.SqliteFactsStore;
import javax.sql.DataSource;

/** Builds the {@link FactsStore} implementations of this module. */
public final class FactsStores {

    private FactsStores() {}

    /**
     * Facts packs in the {@code facts_pack} table of {@code skeptic.db}, one per (PR, head). Needs the workflows
     * schema migrated (migration {@code V002__facts.sql}).
     */
    public static FactsStore sqlite(DataSource dataSource) {
        return new SqliteFactsStore(dataSource);
    }
}
