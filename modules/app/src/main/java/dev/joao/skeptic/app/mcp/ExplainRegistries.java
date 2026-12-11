package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.mcp.explain.ExplainScope;
import dev.joao.skeptic.mcp.explain.ExplainToolRegistry;
import java.util.Optional;
import java.util.function.Function;

/**
 * The tool registry of each explain job (AI-9), built once per job from the scope its token resolved to and kept
 * while the job runs, as {@link AskRegistries} keeps an ask's. Looked up by the whole scope, so a lookup can never hand
 * one job's registry to another's token. Thread-safe.
 */
public final class ExplainRegistries {
    /** How many registries are kept: one explanation of a PR at a time, a few PRs at most on one lane. */
    static final int KEPT = 4;

    private final ScopedRegistries<ExplainScope, ExplainToolRegistry> registries;

    private ExplainRegistries(Optional<Function<ExplainScope, ExplainToolRegistry>> factory) {
        this.registries = new ScopedRegistries<>(factory, KEPT);
    }

    /** Registries built by {@code factory}, as {@code ExplainTools.createRegistry} over the app's ports. */
    public static ExplainRegistries of(Function<ExplainScope, ExplainToolRegistry> factory) {
        return new ExplainRegistries(Optional.of(factory));
    }

    /** No registry: a port the explain tools need has no bean, so an explain token's requests get 503. */
    public static ExplainRegistries unavailable() {
        return new ExplainRegistries(Optional.empty());
    }

    /** The registry of the job {@code scope} names, built on first use. Empty when the tools are unavailable. */
    public Optional<ExplainToolRegistry> of(ExplainScope scope) {
        return registries.of(scope);
    }
}
