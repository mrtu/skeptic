package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** {@link RebaseVerdicts} in memory. The newest recording wins among verdicts for the same head. */
public final class InMemoryRebaseVerdicts implements RebaseVerdicts {
    private final List<RebaseRecord> records = new ArrayList<>();

    @Override
    public synchronized void record(RebaseRecord record) {
        records.removeIf(
                r -> r.pr().equals(record.pr()) && r.from().equals(record.from()) && r.to().equals(record.to()));
        records.add(record);
    }

    @Override
    public synchronized Optional<RebaseRecord> forHead(PrNumber pr, CommitSha head) {
        RebaseRecord found = null;
        for (RebaseRecord r : records) {
            if (r.pr().equals(pr)
                    && r.to().equals(head)
                    && (found == null || !r.recordedAt().isBefore(found.recordedAt()))) {
                found = r;
            }
        }
        return Optional.ofNullable(found);
    }

    @Override
    public synchronized Optional<RebaseRecord> forPair(PrNumber pr, CommitSha from, CommitSha to) {
        return records.stream()
                .filter(r -> r.pr().equals(pr) && r.from().equals(from) && r.to().equals(to))
                .findFirst();
    }

    /** Every verdict held, in recording order. */
    public synchronized List<RebaseRecord> all() {
        return List.copyOf(records);
    }
}
