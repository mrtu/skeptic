package dev.joao.skeptic.app.mcp;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * The tool registries of the jobs whose token is bound to one scope (an ask's, THR-5, or an explanation's, AI-9),
 * built once per job from that scope and kept while the job runs. A registry serves only the scope it was built for,
 * and is looked up by that whole scope, so a lookup can never hand one job's registry to another's token.
 *
 * <p>Such jobs run one at a time on the ask lane, so only the last {@code kept} registries are kept: one evicted while
 * its job still runs is built again. Thread-safe.
 *
 * @param <S> the scope a token resolves to
 * @param <R> the registry built for it
 */
final class ScopedRegistries<S, R> {
    private final Optional<Function<S, R>> factory;
    private final Map<S, R> registries;

    ScopedRegistries(Optional<Function<S, R>> factory, int kept) {
        this.factory = factory;
        this.registries = new LinkedHashMap<>(kept, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<S, R> eldest) {
                return size() > kept;
            }
        };
    }

    /** The registry of the job {@code scope} names, built on first use. Empty when the tools are unavailable. */
    synchronized Optional<R> of(S scope) {
        if (factory.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(registries.computeIfAbsent(scope, factory.get()));
    }
}
