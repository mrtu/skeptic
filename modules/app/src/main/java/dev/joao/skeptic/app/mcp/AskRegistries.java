package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.mcp.ask.AskToolRegistry;
import java.util.Optional;
import java.util.function.Function;

/**
 * The tool registry of each ask job (THR-5, mcp README "What the transport does"), built once per job from the
 * scope its token resolved to and kept while the job runs, so the PR diff the anchor checks need is computed once for
 * every call. A registry serves only the scope it was built for, and is looked up by that whole scope, so a lookup can
 * never hand one job's registry to another's token.
 *
 * <p>The ask lane runs one reply at a time, so only the last few registries are kept: one evicted while its job still
 * runs is built again. Thread-safe.
 */
public final class AskRegistries {
    /** How many registries are kept. One ask runs at a time, the rest is slack for a job ending as the next starts. */
    static final int KEPT = 4;

    private final ScopedRegistries<AskScope, AskToolRegistry> registries;

    private AskRegistries(Optional<Function<AskScope, AskToolRegistry>> factory) {
        this.registries = new ScopedRegistries<>(factory, KEPT);
    }

    /** Registries built by {@code factory}, as {@code AskTools.createRegistry} over the app's ports. */
    public static AskRegistries of(Function<AskScope, AskToolRegistry> factory) {
        return new AskRegistries(Optional.of(factory));
    }

    /** No registry: a port the ask tools need has no bean, so an ask token's requests get 503. */
    public static AskRegistries unavailable() {
        return new AskRegistries(Optional.empty());
    }

    /** The registry of the job {@code scope} names, built on first use. Empty when the tools are unavailable. */
    public Optional<AskToolRegistry> of(AskScope scope) {
        return registries.of(scope);
    }
}
