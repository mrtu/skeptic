package dev.joao.skeptic.findings.internal.edits;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.HumanFinding;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** An {@link EditPayload} as stored JSON, with explicit fields so the stored form doesn't follow the records. */
final class EditJson {
    private static final ObjectMapper JSON = new ObjectMapper();

    private EditJson() {}

    static String encode(EditPayload payload) {
        ObjectNode root = JSON.createObjectNode();
        switch (payload) {
            case EditPayload.Add add -> {
                HumanFinding f = add.finding();
                root.put("severity", f.severity().name());
                root.put("introduced", f.introduced().name());
                put(root, f.text());
                root.put("commit", f.location().commit().hex());
                root.put("path", f.location().path().value());
                root.put("side", f.location().side().name());
                root.put("start", f.location().lines().start());
                root.put("end", f.location().lines().end());
            }
            case EditPayload.Accept accept -> put(root, accept.text());
            case EditPayload.VoidFinding v -> root.put("reason", v.reason());
            case EditPayload.SeverityChange s -> {
                root.put("from", s.from().name());
                root.put("to", s.to().name());
            }
            case EditPayload.Text t -> {
                t.title().ifPresent(v -> root.put("title", v));
                t.where().ifPresent(v -> root.put("where", v));
                t.what().ifPresent(v -> root.put("what", v));
                t.failure().ifPresent(v -> root.put("failure", v));
                t.rule().ifPresent(v -> root.put("rule", v));
            }
        }
        return JSON.writeValueAsString(root);
    }

    static EditPayload decode(EditKind kind, String json) {
        JsonNode root = JSON.readTree(json);
        return switch (kind) {
            case ADD ->
                new EditPayload.Add(new HumanFinding(
                        Severity.valueOf(text(root, "severity")),
                        Introduced.valueOf(text(root, "introduced")),
                        findingText(root),
                        new HumanFinding.Location(
                                CommitSha.of(text(root, "commit")),
                                RepoPath.of(text(root, "path")),
                                Side.valueOf(text(root, "side")),
                                LineRange.of(
                                        root.get("start").asInt(),
                                        root.get("end").asInt()))));
            case ACCEPT -> new EditPayload.Accept(findingText(root));
            case VOID -> new EditPayload.VoidFinding(text(root, "reason"));
            case SEVERITY ->
                new EditPayload.SeverityChange(
                        Severity.valueOf(text(root, "from")), Severity.valueOf(text(root, "to")));
            case TEXT ->
                new EditPayload.Text(
                        optional(root, "title"),
                        optional(root, "where"),
                        optional(root, "what"),
                        optional(root, "failure"),
                        optional(root, "rule"));
        };
    }

    private static void put(ObjectNode root, FindingText text) {
        root.put("title", text.title());
        root.put("where", text.where());
        root.put("what", text.what());
        text.failure().ifPresent(v -> root.put("failure", v));
        root.put("rule", text.rule());
    }

    private static FindingText findingText(JsonNode root) {
        return new FindingText(
                text(root, "title"),
                text(root, "where"),
                text(root, "what"),
                optional(root, "failure"),
                text(root, "rule"));
    }

    private static String text(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null) {
            throw new IllegalArgumentException("stored edit has no " + field);
        }
        return node.asString();
    }

    private static Optional<String> optional(JsonNode root, String field) {
        return root.has(field) ? Optional.of(root.get(field).asString()) : Optional.empty();
    }
}
