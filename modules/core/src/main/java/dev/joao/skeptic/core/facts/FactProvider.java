package dev.joao.skeptic.core.facts;

import java.util.List;

/**
 * Extension point for computing facts. Providers are composed by the analyse module to build a
 * complete facts pack.
 */
public interface FactProvider {
    /**
     * Provides facts for the given context. Returns an empty list if this provider has nothing to
     * contribute.
     */
    List<Fact> provide(FactContext context);
}
