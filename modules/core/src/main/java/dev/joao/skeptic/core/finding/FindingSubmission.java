package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.Severity;
import java.util.List;

/** Input of the {@code submit_finding} tool. Exactly one anchor must be primary. */
public record FindingSubmission(
        FindingFileId id,
        Severity severity,
        String title,
        Introduced introduced,
        List<AnchorInput> anchors,
        List<FlowStep> flow) {
    public FindingSubmission {
        anchors = List.copyOf(anchors);
        flow = List.copyOf(flow);
    }
}
