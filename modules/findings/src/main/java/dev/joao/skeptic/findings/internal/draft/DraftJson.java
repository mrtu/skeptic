package dev.joao.skeptic.findings.internal.draft;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.draft.DraftEvent;
import dev.joao.skeptic.findings.draft.DraftOrigin;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** The stored JSON of a draft's comments and of what was generated, with explicit fields so it doesn't follow records. */
final class DraftJson {
    private static final ObjectMapper JSON = new ObjectMapper();

    private DraftJson() {}

    static String comments(List<StoredDraft.Placed> comments) {
        ArrayNode array = JSON.createArrayNode();
        for (StoredDraft.Placed placed : comments) {
            ObjectNode node = comment(placed.comment());
            node.put("origin", placed.origin().name());
            node.put("posted", placed.posted());
            array.add(node);
        }
        return JSON.writeValueAsString(array);
    }

    static List<StoredDraft.Placed> comments(String json) {
        List<StoredDraft.Placed> comments = new ArrayList<>();
        for (JsonNode node : JSON.readTree(json)) {
            comments.add(new StoredDraft.Placed(
                    comment(node),
                    DraftOrigin.valueOf(node.get("origin").asString()),
                    node.get("posted").asBoolean()));
        }
        return comments;
    }

    static String generated(StoredDraft.Generated generated) {
        ObjectNode root = JSON.createObjectNode();
        root.put("body", generated.body());
        root.put("event", generated.event().name());
        ArrayNode array = root.putArray("comments");
        generated.comments().forEach(c -> array.add(comment(c)));
        return JSON.writeValueAsString(root);
    }

    static StoredDraft.Generated generated(String json) {
        JsonNode root = JSON.readTree(json);
        List<StoredDraft.Comment> comments = new ArrayList<>();
        root.get("comments").forEach(node -> comments.add(comment(node)));
        return new StoredDraft.Generated(
                root.get("body").asString(),
                DraftEvent.valueOf(root.get("event").asString()),
                comments);
    }

    private static ObjectNode comment(StoredDraft.Comment comment) {
        ObjectNode node = JSON.createObjectNode();
        node.put("id", comment.id());
        comment.finding().ifPresent(f -> node.put("finding", f.value()));
        node.put("path", comment.path().value());
        node.put("side", comment.side().name());
        node.put("start", comment.lines().start());
        node.put("end", comment.lines().end());
        node.put("body", comment.body());
        node.put("quoted", comment.quotedSha256());
        return node;
    }

    private static StoredDraft.Comment comment(JsonNode node) {
        JsonNode finding = node.get("finding");
        return new StoredDraft.Comment(
                node.get("id").asString(),
                finding == null ? Optional.empty() : Optional.of(FindingKey.of(finding.asString())),
                RepoPath.of(node.get("path").asString()),
                Side.valueOf(node.get("side").asString()),
                LineRange.of(node.get("start").asInt(), node.get("end").asInt()),
                node.get("body").asString(),
                node.get("quoted").asString());
    }
}
