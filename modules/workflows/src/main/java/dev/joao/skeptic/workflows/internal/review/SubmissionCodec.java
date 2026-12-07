package dev.joao.skeptic.workflows.internal.review;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** A {@link FindingSubmission} as JSON, with explicit fields so the stored form doesn't follow record internals. */
public final class SubmissionCodec {
    private static final ObjectMapper JSON = new ObjectMapper();

    private SubmissionCodec() {}

    public static String encode(FindingSubmission s) {
        ObjectNode root = JSON.createObjectNode();
        root.put("id", s.id().toString());
        root.put("severity", s.severity().name());
        root.put("title", s.title());
        root.put("introduced", s.introduced().name());
        ArrayNode anchors = root.putArray("anchors");
        for (AnchorInput a : s.anchors()) {
            ObjectNode n = anchors.addObject();
            n.put("side", a.side().name());
            n.put("path", a.path().value());
            n.put("start", a.lines().start());
            n.put("end", a.lines().end());
            n.put("quotedText", a.quotedText());
            n.put("role", a.role().name());
        }
        ArrayNode flow = root.putArray("flow");
        for (FlowStep step : s.flow()) {
            ObjectNode n = flow.addObject();
            step.symbol().ifPresent(v -> n.put("symbol", v.value()));
            step.path().ifPresent(v -> n.put("path", v.value()));
            step.line().ifPresent(v -> n.put("line", v));
            n.put("note", step.note());
            n.put("computed", step.computed());
        }
        return JSON.writeValueAsString(root);
    }

    public static FindingSubmission decode(String json) {
        JsonNode root = JSON.readTree(json);
        FindingFileId id = FindingFileId.parse(root.get("id").asString())
                .orElseThrow(() -> new IllegalArgumentException("stored submission has a bad id"));
        List<AnchorInput> anchors = new ArrayList<>();
        for (JsonNode n : root.get("anchors")) {
            anchors.add(new AnchorInput(
                    Side.valueOf(n.get("side").asString()),
                    RepoPath.of(n.get("path").asString()),
                    LineRange.of(n.get("start").asInt(), n.get("end").asInt()),
                    n.get("quotedText").asString(),
                    AnchorRole.valueOf(n.get("role").asString())));
        }
        List<FlowStep> flow = new ArrayList<>();
        for (JsonNode n : root.get("flow")) {
            flow.add(new FlowStep(
                    n.has("symbol") ? Optional.of(SymbolId.of(n.get("symbol").asString())) : Optional.empty(),
                    n.has("path") ? Optional.of(RepoPath.of(n.get("path").asString())) : Optional.empty(),
                    n.has("line") ? OptionalInt.of(n.get("line").asInt()) : OptionalInt.empty(),
                    n.get("note").asString(),
                    n.get("computed").asBoolean()));
        }
        return new FindingSubmission(
                id,
                Severity.valueOf(root.get("severity").asString()),
                root.get("title").asString(),
                Introduced.valueOf(root.get("introduced").asString()),
                anchors,
                flow);
    }
}
