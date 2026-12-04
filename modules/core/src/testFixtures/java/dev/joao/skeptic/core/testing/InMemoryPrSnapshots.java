package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** {@link PrSnapshots} in memory. */
public final class InMemoryPrSnapshots implements PrSnapshots {
    private final List<PrSnapshot> snapshots = new ArrayList<>();

    @Override
    public synchronized void save(PrSnapshot snapshot) {
        snapshots.removeIf(s -> s.pr().equals(snapshot.pr()) && s.head().equals(snapshot.head()));
        snapshots.add(snapshot);
    }

    @Override
    public synchronized Optional<PrSnapshot> latest(PrNumber pr) {
        return history(pr).stream().findFirst();
    }

    @Override
    public synchronized Optional<PrSnapshot> at(PrNumber pr, CommitSha head) {
        return snapshots.stream()
                .filter(s -> s.pr().equals(pr) && s.head().equals(head))
                .findFirst();
    }

    @Override
    public synchronized List<PrSnapshot> history(PrNumber pr) {
        return snapshots.stream()
                .filter(s -> s.pr().equals(pr))
                .sorted(Comparator.comparing(PrSnapshot::syncedAt).reversed())
                .toList();
    }

    @Override
    public synchronized List<PrNumber> list() {
        return snapshots.stream()
                .map(PrSnapshot::pr)
                .distinct()
                .sorted(Comparator.comparing(PrNumber::value))
                .toList();
    }

    synchronized List<PrSnapshot> all() {
        return new ArrayList<>(snapshots);
    }
}
