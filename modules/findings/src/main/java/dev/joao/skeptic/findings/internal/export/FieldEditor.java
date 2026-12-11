package dev.joao.skeptic.findings.internal.export;

import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ParseResult;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileWriter;
import dev.joao.skeptic.reviewfile.edit.EditResult;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces the title and some fields of one finding block (wave M2a review, X-1). {@code ReviewFileEditor} has no such
 * operation, so this one works on the parsed blocks: it rewrites the block's text, then parses the whole file again, so
 * the result carries the parsed fields a fresh parse of the written file would. Every other block is unchanged.
 *
 * <p>A field's value runs from its {@code **Field:**} marker to the next {@code ·} that another field's marker follows
 * (a {@code ·} inside the value is text, F13-8), or the end of the line. When it runs
 * to the end of the line, the lines that continue it (not blank, not another field, not a heading) go too, up to a code
 * fence: a fence and the lines of a fenced block are never removed or read as fields (wave M2b review, E-1). A field
 * the block lacks is added as a new {@code - **Field:**} line after the last field line.
 */
final class FieldEditor {
    private static final Pattern HEADING = Pattern.compile("^(#{1,6}[ \\t]*\\S+[ \\t]*[-–—][ \\t]*)(.*)$");
    private static final Pattern FIELD_LINE = Pattern.compile("^[ \\t]*[-*][ \\t]+\\*\\*[A-Za-z][A-Za-z ]*:?\\*\\*.*$");
    private static final Pattern FENCE = Pattern.compile("[ \\t]*(?:```|~~~)");
    /** A middle dot that ends a field: another field's marker follows it on the line. */
    private static final Pattern SEPARATOR = Pattern.compile("·[ \\t]*\\*\\*[A-Za-z][A-Za-z ]*:\\*\\*");

    private static final Pattern NOT_ONE_LINE = Pattern.compile("\\R|[\\p{Cc}&&[^\\t]]");

    private static final ReviewFileWriter WRITER = ReviewFileWriter.create();

    private FieldEditor() {}

    /**
     * @param fields new values by field name, such as {@code What}, in the order missing ones are added
     */
    static EditResult<ReviewFile> replace(
            ReviewFile file, FindingFileId id, Optional<String> title, Map<String, String> fields) {
        List<Block> blocks = file.blocks();
        int index = -1;
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i) instanceof FindingBlock f && f.id().equals(id)) {
                if (index >= 0) {
                    return EditResult.rejected("R011: finding " + id + " appears more than once");
                }
                index = i;
            }
        }
        if (index < 0) {
            return EditResult.rejected("no finding " + id + " in the Findings section");
        }
        // Each value is written as one line: a line break would end the field, and what follows would read as the
        // block's next line, another field included (THR review T2-3)
        List<String> broken = new ArrayList<>();
        title.filter(FieldEditor::notOneLine).ifPresent(t -> broken.add("the title of " + id + " is not one line"));
        fields.forEach((name, value) -> {
            if (notOneLine(value)) {
                broken.add(name + " of " + id + " is not one line");
            }
        });
        if (!broken.isEmpty()) {
            return EditResult.rejected(broken);
        }
        String raw = ((FindingBlock) blocks.get(index)).rawText();
        List<String> lines = new ArrayList<>(List.of(raw.split("\n", -1)));
        if (title.isPresent()) {
            Matcher heading = HEADING.matcher(lines.getFirst());
            if (!heading.matches()) {
                return EditResult.rejected("finding " + id + " has a heading with no title to replace");
            }
            lines.set(0, heading.group(1) + title.get());
        }
        for (Map.Entry<String, String> field : new LinkedHashMap<>(fields).entrySet()) {
            setField(lines, field.getKey(), field.getValue());
        }
        String edited = String.join("\n", lines);

        StringBuilder text = new StringBuilder();
        for (int i = 0; i < blocks.size(); i++) {
            text.append(i == index ? edited : blockText(blocks.get(i)));
        }
        ParseResult parsed = ReviewFileParser.create().parse(text.toString().getBytes(StandardCharsets.UTF_8));
        Optional<ReviewFile> result = parsed.file();
        if (result.isEmpty()
                || result.get().blocks().size() != blocks.size()
                || !(result.get().blocks().get(index) instanceof FindingBlock f)
                || !f.id().equals(id)) {
            return EditResult.rejected("the new text of " + id + " does not read back as the same finding");
        }
        return EditResult.applied(result.get());
    }

    /** A line break, or another control character a line cannot hold. A tab is allowed. */
    private static boolean notOneLine(String value) {
        return NOT_ONE_LINE.matcher(value).find();
    }

    private static void setField(List<String> lines, String name, String value) {
        String marker = "**" + name + ":**";
        boolean[] fenced = fenced(lines);
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            int at = line.indexOf(marker);
            if (at < 0 || fenced[i]) {
                continue;
            }
            int start = at + marker.length();
            // A middle dot inside the value is text: only one followed by another field's marker ends the field (F13-8)
            Matcher next = SEPARATOR.matcher(line);
            int separator = next.find(start) ? next.start() : -1;
            if (separator >= 0) {
                lines.set(i, line.substring(0, start) + " " + value + " " + line.substring(separator));
                return;
            }
            lines.set(i, line.substring(0, start) + " " + value);
            while (i + 1 < lines.size() && continues(lines.get(i + 1))) {
                lines.remove(i + 1);
            }
            return;
        }
        int last = 0;
        for (int i = 1; i < lines.size(); i++) {
            if (!fenced[i] && FIELD_LINE.matcher(lines.get(i)).matches()) {
                last = i;
            }
        }
        lines.add(last + 1, "- " + marker + " " + value);
    }

    /**
     * A line that continues the field above it: not blank, not another field, not a heading, and not a code fence.
     * A fence and everything after it stay, so an edit never cuts a fenced block in half (wave M2b review, E-1).
     */
    private static boolean continues(String line) {
        String s = line.strip();
        return !s.isEmpty()
                && !s.startsWith("#")
                && !FENCE.matcher(line).lookingAt()
                && !FIELD_LINE.matcher(line).matches();
    }

    /** For each line, whether it is a fence or inside a fenced block: never a field line. */
    private static boolean[] fenced(List<String> lines) {
        boolean[] out = new boolean[lines.size()];
        boolean open = false;
        for (int i = 0; i < lines.size(); i++) {
            boolean fence = FENCE.matcher(lines.get(i)).lookingAt();
            out[i] = open || fence;
            if (fence) {
                open = !open;
            }
        }
        return out;
    }

    private static String blockText(Block block) {
        return new String(WRITER.write(new ReviewFile(List.of(block))), StandardCharsets.UTF_8);
    }
}
