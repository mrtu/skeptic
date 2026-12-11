package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.app.api.findings.FindingJson.ClosedEditJson;
import dev.joao.skeptic.app.api.findings.FindingJson.Extras;
import dev.joao.skeptic.app.api.findings.FindingJson.PendingEditJson;
import dev.joao.skeptic.app.api.findings.FindingJson.ReopenAs;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.findings.thread.Threads;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * What a {@code Finding} carries beside the store's view (DESIGN §7.8, THR §3): its pending and closed edits, the
 * agent's proposals still waiting (never among the pending edits) and the size of its thread.
 */
@Component
public class FindingExtras {
    /**
     * The most closed edits a finding carries in {@code /findings}, the newest (F17-3). The rest are in
     * {@code /closed-edits}.
     */
    static final int FINDING_CLOSED_EDITS = 10;

    private final PendingEdits edits;
    private final Threads threads;
    private final ReopenProbe reopen;

    public FindingExtras(PendingEdits edits, Threads threads, ReopenProbe reopen) {
        this.edits = edits;
        this.threads = threads;
        this.reopen = reopen;
    }

    /** How a reopen would be exported now. */
    public ReopenAs reopenAs() {
        return ReopenAs.of(reopen);
    }

    /** One finding's, with every closed edit. */
    public Extras of(FindingKey key) {
        ReopenAs as = reopenAs();
        return new Extras(
                edits.pending(key).stream().map(e -> PendingEditJson.of(e, as)).toList(),
                edits.closed(key).stream().map(c -> ClosedEditJson.of(c, as)).toList(),
                edits.proposals(key).stream()
                        .map(p -> PendingEditJson.of(p, as))
                        .toList(),
                threads.size(key));
    }

    /** Every finding's of a PR, each with its newest {@link #FINDING_CLOSED_EDITS} closed edits. */
    public Map<FindingKey, Extras> of(PrNumber pr, List<FindingKey> keys) {
        ReopenAs as = reopenAs();
        Map<FindingKey, List<PendingEditJson>> pending = edits.pending(pr).stream()
                .collect(Collectors.groupingBy(
                        PendingEdit::finding, Collectors.mapping(e -> PendingEditJson.of(e, as), Collectors.toList())));
        // Newest first, so each finding keeps its newest few (F17-3)
        Map<FindingKey, List<ClosedEditJson>> closed = edits.closed(pr).stream()
                .collect(Collectors.groupingBy(
                        c -> c.edit().finding(),
                        Collectors.collectingAndThen(
                                Collectors.mapping(c -> ClosedEditJson.of(c, as), Collectors.toList()),
                                list -> list.subList(0, Math.min(list.size(), FINDING_CLOSED_EDITS)))));
        Map<FindingKey, List<PendingEditJson>> proposals = edits.proposals(pr).stream()
                .collect(Collectors.groupingBy(
                        p -> p.edit().finding(),
                        Collectors.mapping(p -> PendingEditJson.of(p, as), Collectors.toList())));
        return keys.stream()
                .distinct()
                .collect(Collectors.toMap(
                        k -> k,
                        k -> new Extras(
                                pending.getOrDefault(k, List.of()),
                                closed.getOrDefault(k, List.of()),
                                proposals.getOrDefault(k, List.of()),
                                threads.size(k))));
    }
}
