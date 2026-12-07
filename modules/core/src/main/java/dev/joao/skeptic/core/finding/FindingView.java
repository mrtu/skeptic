package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import java.util.List;
import java.util.Optional;

/**
 * A finding as other modules see it.
 *
 * @param fileId absent until the finding is written to the review file
 * @param severity the current severity, which may differ from the letter in {@code fileId}
 * @param introduced absent when nothing said whether the PR introduced it, as for a finding only in the review file
 */
public record FindingView(
        FindingKey key,
        PrNumber pr,
        Optional<FindingFileId> fileId,
        Severity severity,
        String title,
        Optional<Introduced> introduced,
        FindingOrigin origin,
        FindingStatus status,
        List<Anchor> anchors,
        List<FlowStep> flow) {
    public FindingView {
        anchors = List.copyOf(anchors);
        flow = List.copyOf(flow);
    }

    /** A finding whose introduction is known. */
    public FindingView(
            FindingKey key,
            PrNumber pr,
            Optional<FindingFileId> fileId,
            Severity severity,
            String title,
            Introduced introduced,
            FindingOrigin origin,
            FindingStatus status,
            List<Anchor> anchors,
            List<FlowStep> flow) {
        this(key, pr, fileId, severity, title, Optional.of(introduced), origin, status, anchors, flow);
    }
}
