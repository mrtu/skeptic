package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.reviewfile.Finding;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A finding's text as the review file last had it in the Findings section ({@code finding.file_text_json}, V14), and
 * the SHA-256 of its block as {@code finding.file_block_hash}. The merge and the export write it, a reopen writes it
 * back (THR-2), and a proposal's basis and the history's snapshots read it.
 *
 * <p>It holds the view's fields, which have lost their Markdown, and since FIX-34 (THR review T2-2) the block as the
 * file had it ({@code block}): a reopen writes that back as it is, and the hash is the block's, so a re-review that
 * rewrites only a code block or a continuation line changes it. A finding stored before has no block: a reopen then
 * writes the fields, and says so.
 */
public final class FileText {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern HEADING = Pattern.compile("^#{1,6}[ \\t]*\\S+[ \\t]*[-–—][ \\t]*(.*)$");
    private static final Pattern FIELD_LINE = Pattern.compile("^[ \\t]*[-*][ \\t]+\\*\\*[A-Za-z][A-Za-z ]*:?\\*\\*.*$");
    private static final Pattern FENCE = Pattern.compile("^[ \\t]*(?:```|~~~)");
    private static final Pattern SEPARATOR = Pattern.compile("[ \\t]*·[ \\t]*\\*\\*[A-Za-z][A-Za-z ]*:\\*\\*");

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
        finding.block().ifPresent(v -> root.put("block", v));
        return JSON.writeValueAsString(root);
    }

    /** The hash a proposal's basis compares: of the block as the file has it, else of the stored fields. */
    public static String hash(Finding finding) {
        return AnchorRows.sha256(finding.block().orElseGet(() -> encode(finding)));
    }

    /** Stores the text of {@code finding} on the finding row {@code key}. Runs in the caller's transaction. */
    public static void store(JdbcClient jdbc, String key, Finding finding) {
        jdbc.sql("UPDATE finding SET file_text_json = ?, file_block_hash = ? WHERE key = ?")
                .param(encode(finding))
                .param(hash(finding))
                .param(key)
                .update();
    }

    /** The finding's block as the file last had it, empty when none is stored: a finding stored before FIX-34. */
    public static Optional<String> block(@Nullable String json) {
        return json == null ? Optional.empty() : field(JSON.readTree(json), "block");
    }

    /**
     * The stored text as the fields an edit writes, as the view read them (Markdown gone), empty when none is stored or
     * a required field is missing.
     */
    public static Optional<FindingText> text(@Nullable String json) {
        if (json == null) {
            return Optional.empty();
        }
        JsonNode root = JSON.readTree(json);
        return fields(root, Optional.empty());
    }

    /**
     * {@link #text}, but a field that is one line in the stored block keeps its Markdown (backticks, emphasis, links),
     * as the block has it: what a finding written anew from the stored one, such as a reopen with a new id, should be
     * written with (THR review T2-2). One that runs over several lines, or a block not stored, gives the view's value.
     */
    public static Optional<FindingText> formattedText(@Nullable String json) {
        if (json == null) {
            return Optional.empty();
        }
        JsonNode root = JSON.readTree(json);
        return fields(root, field(root, "block"));
    }

    private static Optional<FindingText> fields(JsonNode root, Optional<String> block) {
        Optional<String> where = formatted(block, "Where").or(() -> field(root, "where"));
        Optional<String> what = formatted(block, "What").or(() -> field(root, "what"));
        Optional<String> rule = formatted(block, "Rule").or(() -> field(root, "rule"));
        if (where.isEmpty() || what.isEmpty() || rule.isEmpty()) {
            return Optional.empty();
        }
        Optional<String> title = block.flatMap(FileText::title).or(() -> field(root, "title"));
        return Optional.of(new FindingText(
                title.orElse(""),
                where.get(),
                what.get(),
                formatted(block, "Failure").or(() -> field(root, "failure")),
                rule.get()));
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

    private static Optional<String> title(String block) {
        Matcher m = HEADING.matcher(block.lines().findFirst().orElse(""));
        return m.matches() ? Optional.of(m.group(1).strip()).filter(t -> !t.isEmpty()) : Optional.empty();
    }

    /**
     * The value of {@code **name:**} as the block writes it, when it is one line: up to the next field on its line, and
     * not continued on the next line. Empty when the block has no such field, or it runs over several lines.
     */
    static Optional<String> formatted(Optional<String> block, String name) {
        if (block.isEmpty()) {
            return Optional.empty();
        }
        List<String> lines = block.get().lines().toList();
        String marker = "**" + name + ":**";
        boolean fenced = false;
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (FENCE.matcher(line).lookingAt()) {
                fenced = !fenced;
                continue;
            }
            int at = line.indexOf(marker);
            if (fenced || at < 0 || !FIELD_LINE.matcher(line).matches()) {
                continue;
            }
            int start = at + marker.length();
            Matcher next = SEPARATOR.matcher(line);
            boolean ends = next.find(start);
            String value = (ends ? line.substring(start, next.start()) : line.substring(start)).strip();
            if (!ends && i + 1 < lines.size() && continues(lines.get(i + 1))) {
                return Optional.empty();
            }
            return Optional.of(value).filter(v -> !v.isEmpty());
        }
        return Optional.empty();
    }

    /** A line that continues the field above it: not blank, not another field, not a heading. */
    private static boolean continues(String line) {
        String s = line.strip();
        return !s.isEmpty() && !s.startsWith("#") && !FIELD_LINE.matcher(line).matches();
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
