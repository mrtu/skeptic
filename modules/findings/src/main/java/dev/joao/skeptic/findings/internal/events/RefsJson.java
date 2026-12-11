package dev.joao.skeptic.findings.internal.events;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.events.EventRefs;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** {@link EventRefs} as {@code finding_event.refs_json}, with the OpenAPI field names. */
final class RefsJson {
    private static final ObjectMapper JSON = new ObjectMapper();

    private RefsJson() {}

    static String encode(EventRefs refs) {
        ObjectNode root = JSON.createObjectNode();
        refs.edit().ifPresent(e -> root.put("edit", e.value()));
        refs.message().ifPresent(m -> root.put("message", m));
        refs.job().ifPresent(j -> root.put("job", j.value()));
        refs.logEntry().ifPresent(l -> root.put("logEntry", l));
        refs.rollbackOf().ifPresent(r -> root.put("rollbackOf", r));
        return JSON.writeValueAsString(root);
    }

    static EventRefs decode(String json) {
        JsonNode root = JSON.readTree(json);
        return new EventRefs(
                SnapshotJson.text(root, "edit").map(EditId::of),
                SnapshotJson.text(root, "message"),
                SnapshotJson.text(root, "job").map(JobId::of),
                SnapshotJson.text(root, "logEntry"),
                SnapshotJson.text(root, "rollbackOf"));
    }
}
