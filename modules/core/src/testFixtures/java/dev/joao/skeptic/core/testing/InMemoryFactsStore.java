package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory fake for {@link FactsStore}. Thread-safe. */
public final class InMemoryFactsStore implements FactsStore {
    private final Map<Key, FactsPack> packs = new ConcurrentHashMap<>();

    @Override
    public void save(FactsPack pack) {
        packs.put(new Key(pack.pr(), pack.head()), pack);
    }

    @Override
    public Optional<FactsPack> latest(PrNumber pr) {
        return packs.values().stream().filter(p -> p.pr().equals(pr)).max(Comparator.comparing(FactsPack::generatedAt));
    }

    @Override
    public Optional<FactsPack> at(PrNumber pr, CommitSha head) {
        return Optional.ofNullable(packs.get(new Key(pr, head)));
    }

    private record Key(PrNumber pr, CommitSha head) {}
}
