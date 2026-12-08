package dev.joao.skeptic.findings.internal.anchors;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.reviewfile.DispositionRow;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.LogEntry;
import java.util.List;
import java.util.Optional;

/** Finds the log entry where a finding's block last changed. See {@code AnchorService.lastChange}. */
final class CarryForward {
    private CarryForward() {}

    static Optional<LogEntry> lastChange(Finding finding, List<LogEntry> newestFirst, Optional<Finding> previous) {
        if (newestFirst.isEmpty()) {
            return Optional.empty();
        }
        if (previous.isPresent() && !previous.get().where().equals(finding.where())) {
            return Optional.of(newestFirst.getFirst());
        }
        Optional<LogEntry> changed = Optional.empty();
        Optional<Disposition> before = Optional.empty();
        for (LogEntry entry : newestFirst.reversed()) {
            Optional<Disposition> now = entry.dispositions().stream()
                    .filter(r -> r.id().equals(finding.id()))
                    .map(DispositionRow::disposition)
                    .findFirst();
            if (now.isEmpty()) {
                continue;
            }
            boolean raised = before.isEmpty();
            boolean regressed = now.get() == Disposition.REGRESSED;
            boolean reopened = now.get().keepsFindingOpen()
                    && before.map(d -> !d.keepsFindingOpen()).orElse(false);
            if (raised || regressed || reopened) {
                changed = Optional.of(entry);
            }
            before = now;
        }
        return changed;
    }
}
