package dev.joao.skeptic.analyse.internal.facts;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Provides prior finding facts, dispositions and pending decisions. */
public class PriorFindingsFactProvider implements FactProvider {
    private final FindingQuery findings;

    public PriorFindingsFactProvider(FindingQuery findings) {
        this.findings = findings;
    }

    @Override
    public List<Fact> provide(FactContext context) {
        List<Fact> facts = new ArrayList<>();

        // Prior findings
        List<FindingView> priorFindings = findings.findings(context.scope().pr());
        if (!priorFindings.isEmpty()) {
            facts.add(new Fact(
                    "F0",
                    FactKind.PRIOR_FINDINGS,
                    FactSource.FINDINGS,
                    context.scope().head(),
                    priorFindings.size() + " prior findings",
                    JsonUtil.toJson(Map.of(
                            "count", priorFindings.size(),
                            "ids",
                                    priorFindings.stream()
                                            .map(f -> f.fileId().toString())
                                            .toList()))));
        }

        // Dispositions
        Map<FindingFileId, Disposition> dispositions =
                findings.latestDispositions(context.scope().pr());
        if (!dispositions.isEmpty()) {
            facts.add(new Fact(
                    "F0",
                    FactKind.PRIOR_FINDINGS,
                    FactSource.FINDINGS,
                    context.scope().head(),
                    dispositions.size() + " dispositions",
                    JsonUtil.toJson(Map.of(
                            "count", dispositions.size(),
                            "byDisposition", groupByDisposition(dispositions)))));
        }

        // Pending decisions
        Map<FindingFileId, FindingView> pending =
                findings.pendingDecisions(context.scope().pr());
        if (!pending.isEmpty()) {
            facts.add(new Fact(
                    "F0",
                    FactKind.PENDING_DECISION,
                    FactSource.FINDINGS,
                    context.scope().head(),
                    pending.size() + " pending decisions",
                    JsonUtil.toJson(Map.of(
                            "count", pending.size(),
                            "ids",
                                    pending.keySet().stream()
                                            .map(FindingFileId::toString)
                                            .toList()))));
        }

        return facts;
    }

    private Map<String, Long> groupByDisposition(Map<FindingFileId, Disposition> dispositions) {
        return dispositions.values().stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        Disposition::toString, java.util.stream.Collectors.counting()));
    }
}
