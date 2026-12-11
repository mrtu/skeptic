package dev.joao.skeptic.findings.internal.events;

import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import dev.joao.skeptic.findings.internal.FileText;
import dev.joao.skeptic.findings.internal.SqliteFindings;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A {@link FindingSnapshot} from the rows the triggers capture, and as {@code finding_event.before_json} or {@code
 * after_json}: explicit fields, at most {@link #MAX_BYTES}.
 */
public final class SnapshotJson {
    /** The most a snapshot takes as JSON (finding-threads §4.2). */
    static final int MAX_BYTES = 16 * 1024;

    private static final ObjectMapper JSON = new ObjectMapper();

    private SnapshotJson() {}

    /**
     * The snapshot of a finding row and its anchor rows, as {@code json_object} wrote them or as read now.
     *
     * @param finding the {@code finding} row, empty when there is none
     */
    static Optional<FindingSnapshot> of(Optional<JsonNode> finding, List<JsonNode> anchors) {
        return of(finding, anchors, Optional.empty());
    }

    /** {@link #of(Optional, List)}, with the ids of the edits pending at the time, when known. */
    static Optional<FindingSnapshot> of(
            Optional<JsonNode> finding, List<JsonNode> anchors, Optional<List<EditId>> pending) {
        return finding.map(row -> {
            Optional<String> text = text(row, "file_text_json");
            Optional<JsonNode> primary = anchors.stream()
                    .filter(a -> "PRIMARY".equals(text(a, "role").orElse("")))
                    .min(Comparator.comparingInt(a -> a.path("position").asInt()));
            boolean truncated =
                    row.has("truncated") || primary.map(a -> a.has("truncated")).orElse(false);
            return new FindingSnapshot(
                    FindingStatus.valueOf(text(row, "status").orElseThrow()),
                    Severity.valueOf(text(row, "current_severity").orElseThrow()),
                    text(row, "file_id").flatMap(FindingFileId::parse),
                    SqliteFindings.origin(text(row, "origin").orElseThrow()),
                    text(row, "title").orElse(""),
                    text(row, "merged_where"),
                    text.flatMap(t -> FileText.field(t, "what")),
                    text.flatMap(t -> FileText.field(t, "failure")),
                    text.flatMap(t -> FileText.field(t, "rule")),
                    primary.map(SnapshotJson::anchor),
                    truncated,
                    pending,
                    anchors.stream()
                            .filter(a -> !"PRIMARY".equals(text(a, "role").orElse("")))
                            .sorted(Comparator.comparingInt(
                                    a -> a.path("position").asInt()))
                            .map(SnapshotJson::anchor)
                            .toList());
        });
    }

    private static FindingSnapshot.SnapshotAnchor anchor(JsonNode a) {
        return new FindingSnapshot.SnapshotAnchor(
                CommitSha.of(text(a, "commit_sha").orElseThrow()),
                RepoPath.of(text(a, "path").orElseThrow()),
                Side.valueOf(text(a, "side").orElseThrow()),
                LineRange.of(a.path("line_start").asInt(), a.path("line_end").asInt()),
                text(a, "status").map(AnchorStatus::valueOf),
                text(a, "quoted_sha256"));
    }

    /** The snapshot as stored, cut until it fits {@link #MAX_BYTES}. */
    static String encode(FindingSnapshot snapshot) {
        FindingSnapshot s = snapshot;
        int limit = 8_000;
        String json = write(s);
        while (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES && limit > 0) {
            s = cut(snapshot, limit);
            json = write(s);
            limit /= 2;
        }
        return json;
    }

    private static FindingSnapshot cut(FindingSnapshot s, int limit) {
        return new FindingSnapshot(
                s.status(),
                s.severity(),
                s.fileId(),
                s.origin(),
                cut(s.title(), limit),
                s.where().map(w -> cut(w, limit)),
                s.what().map(w -> cut(w, limit)),
                s.failure().map(w -> cut(w, limit)),
                s.rule().map(w -> cut(w, limit)),
                s.anchor()
                        .map(a -> new FindingSnapshot.SnapshotAnchor(
                                a.commit(),
                                RepoPath.of(cut(a.path().value(), Math.max(limit, 64))),
                                a.side(),
                                a.lines(),
                                a.state(),
                                a.quotedSha256())),
                true,
                s.pendingEdits(),
                // About 200 bytes each: fewer as the text is cut harder, none at the last
                s.related().subList(0, Math.min(s.related().size(), limit / 64)));
    }

    /** At most {@code limit} code points. */
    private static String cut(String text, int limit) {
        if (text.codePointCount(0, text.length()) <= limit) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, limit));
    }

    private static String write(FindingSnapshot s) {
        ObjectNode root = JSON.createObjectNode();
        root.put("status", s.status().name());
        root.put("severity", s.severity().name());
        s.fileId().ifPresent(id -> root.put("fileId", id.toString()));
        root.put("origin", s.origin().name());
        root.put("title", s.title());
        s.where().ifPresent(v -> root.put("where", v));
        s.what().ifPresent(v -> root.put("what", v));
        s.failure().ifPresent(v -> root.put("failure", v));
        s.rule().ifPresent(v -> root.put("rule", v));
        s.anchor().ifPresent(a -> anchor(root.putObject("anchor"), a));
        if (s.truncated()) {
            root.put("truncated", true);
        }
        if (!s.related().isEmpty()) {
            var related = root.putArray("related");
            s.related().forEach(a -> anchor(related.addObject(), a));
        }
        s.pendingEdits().ifPresent(ids -> {
            var pending = root.putArray("pending");
            ids.forEach(id -> pending.add(id.value()));
        });
        return JSON.writeValueAsString(root);
    }

    private static void anchor(ObjectNode n, FindingSnapshot.SnapshotAnchor a) {
        n.put("commit", a.commit().hex());
        n.put("path", a.path().value());
        n.put("side", a.side().name());
        n.put("start", a.lines().start());
        n.put("end", a.lines().end());
        a.state().ifPresent(st -> n.put("state", st.name()));
        a.quotedSha256().ifPresent(h -> n.put("sha256", h));
    }

    public static FindingSnapshot decode(String json) {
        JsonNode root = JSON.readTree(json);
        return new FindingSnapshot(
                FindingStatus.valueOf(text(root, "status").orElseThrow()),
                Severity.valueOf(text(root, "severity").orElseThrow()),
                text(root, "fileId").flatMap(FindingFileId::parse),
                FindingOrigin.valueOf(text(root, "origin").orElseThrow()),
                text(root, "title").orElse(""),
                text(root, "where"),
                text(root, "what"),
                text(root, "failure"),
                text(root, "rule"),
                root.has("anchor") ? Optional.of(storedAnchor(root.get("anchor"))) : Optional.empty(),
                root.path("truncated").asBoolean(false),
                pending(root),
                related(root));
    }

    private static List<FindingSnapshot.SnapshotAnchor> related(JsonNode root) {
        JsonNode related = root.get("related");
        if (related == null || !related.isArray()) {
            return List.of();
        }
        List<FindingSnapshot.SnapshotAnchor> out = new java.util.ArrayList<>();
        related.forEach(n -> out.add(storedAnchor(n)));
        return out;
    }

    private static Optional<List<EditId>> pending(JsonNode root) {
        JsonNode pending = root.get("pending");
        if (pending == null || !pending.isArray()) {
            return Optional.empty();
        }
        List<EditId> ids = new java.util.ArrayList<>();
        pending.forEach(n -> ids.add(EditId.of(n.asString())));
        return Optional.of(ids);
    }

    private static FindingSnapshot.SnapshotAnchor storedAnchor(JsonNode a) {
        return new FindingSnapshot.SnapshotAnchor(
                CommitSha.of(text(a, "commit").orElseThrow()),
                RepoPath.of(text(a, "path").orElseThrow()),
                Side.valueOf(text(a, "side").orElseThrow()),
                LineRange.of(a.path("start").asInt(), a.path("end").asInt()),
                text(a, "state").map(AnchorStatus::valueOf),
                text(a, "sha256"));
    }

    /** The field as text, empty when absent or null. */
    static Optional<String> text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? Optional.empty() : Optional.of(v.asString());
    }
}
