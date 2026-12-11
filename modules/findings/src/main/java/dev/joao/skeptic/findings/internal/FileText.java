package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.reviewfile.Finding;
import java.time.LocalDate;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A finding's text as the review file last had it in the Findings section ({@code finding.file_text_json}, V14), and
 * its SHA-256 as {@code finding.file_block_hash}. The merge and the export write it, a reopen writes it back (THR-2),
 * and a proposal's basis and the history's snapshots read it. The view's fields, so Markdown emphasis and backticks
 * are already gone: a reopened finding comes back with its words, not its formatting.
 */
public final class FileText {
    private static final ObjectMapper JSON = new ObjectMapper();

    private FileText() {}

    /** The stored form of a finding of the review file. */
    public static String encode(Finding finding) {
        ObjectNode root = JSON.createObjectNode();
        root.put("title", finding.title());
        finding.where().ifPresent(v -> root.put("where", v));
        finding.what().ifPresent(v -> root.put("what", v));
        finding.failure().ifPresent(v -> root.put("failure", v));
        finding.rule().ifPresent(v -> root.put("rule", v));
        finding.raised().ifPresent(v -> root.put("raised", v.toString()));
        return JSON.writeValueAsString(root);
    }

    /** Stores the text of {@code finding} on the finding row {@code key}. Runs in the caller's transaction. */
    public static void store(JdbcClient jdbc, String key, Finding finding) {
        String json = encode(finding);
        jdbc.sql("UPDATE finding SET file_text_json = ?, file_block_hash = ? WHERE key = ?")
                .param(json)
                .param(AnchorRows.sha256(json))
                .param(key)
                .update();
    }

    /** The stored text as the fields an edit writes, empty when none is stored or a required field is missing. */
    public static Optional<FindingText> text(@Nullable String json) {
        if (json == null) {
            return Optional.empty();
        }
        JsonNode root = JSON.readTree(json);
        Optional<String> where = field(root, "where");
        Optional<String> what = field(root, "what");
        Optional<String> rule = field(root, "rule");
        if (where.isEmpty() || what.isEmpty() || rule.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new FindingText(
                field(root, "title").orElse(""), where.get(), what.get(), field(root, "failure"), rule.get()));
    }

    /** The stored {@code Raised} date. */
    public static Optional<LocalDate> raised(@Nullable String json) {
        if (json == null) {
            return Optional.empty();
        }
        try {
            return field(JSON.readTree(json), "raised").map(LocalDate::parse);
        } catch (java.time.format.DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /** One stored field, for the history's snapshots. */
    public static Optional<String> field(@Nullable String json, String name) {
        return json == null ? Optional.empty() : field(JSON.readTree(json), name);
    }

    private static Optional<String> field(JsonNode root, String name) {
        JsonNode v = root.get(name);
        return v == null || v.isNull() ? Optional.empty() : Optional.of(v.asString());
    }

    /** The stored text of the finding {@code key}, if any. */
    public static Optional<String> json(JdbcClient jdbc, String key) {
        return jdbc.sql("SELECT file_text_json FROM finding WHERE key = ?")
                .param(key)
                .query((rs, row) -> Optional.ofNullable(rs.getString(1)))
                .optional()
                .flatMap(o -> o);
    }
}
