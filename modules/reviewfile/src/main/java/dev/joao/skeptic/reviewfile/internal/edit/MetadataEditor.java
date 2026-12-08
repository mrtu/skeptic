package dev.joao.skeptic.reviewfile.internal.edit;

import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.MetadataBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.edit.EditResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Replaces the value of one row in the metadata table, leaving every other row byte for byte. */
public final class MetadataEditor {

    private static final Pattern LINE = Pattern.compile("(?<=\n)");
    private static final Pattern SEPARATOR_ROW = Pattern.compile("\\s*\\|[\\s:|-]+\\|\\s*");

    private MetadataEditor() {}

    public static EditResult<ReviewFile> setRow(ReviewFile file, String key, String value) {
        List<String> problems = new ArrayList<>();
        Blocks.singleLineProblem("the value of " + key, value).ifPresent(problems::add);
        if (value.indexOf('|') >= 0) {
            problems.add("the value of " + key + " contains '|', which would split the table cell");
        }
        List<Block> blocks = new ArrayList<>(file.blocks());
        Optional<Integer> index = metadataIndex(blocks);
        if (index.isEmpty()) {
            problems.add("the file has no metadata table");
        }
        if (!problems.isEmpty() || index.isEmpty()) {
            return EditResult.rejected(problems);
        }

        MetadataBlock table = (MetadataBlock) blocks.get(index.get());
        StringBuilder text = new StringBuilder();
        boolean replaced = false;
        for (String line : LINE.splitAsStream(table.rawText()).toList()) {
            Optional<String> keyCell = replaced ? Optional.empty() : keyCell(line);
            if (keyCell.isPresent() && Blocks.stripMarkdown(keyCell.get()).equals(key)) {
                String ending = line.endsWith("\n") ? "\n" : "";
                text.append("| ").append(keyCell.get().strip()).append(" | ");
                text.append(value.strip()).append(" |").append(ending);
                replaced = true;
            } else {
                text.append(line);
            }
        }
        if (!replaced) {
            return EditResult.rejected("the metadata table has no '" + key + "' row");
        }
        blocks.set(index.get(), Blocks.reparse(text.toString(), MetadataBlock.class));
        return EditResult.applied(new ReviewFile(blocks));
    }

    private static Optional<Integer> metadataIndex(List<Block> blocks) {
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i) instanceof MetadataBlock) {
                return Optional.of(i);
            }
        }
        return Optional.empty();
    }

    /** The raw first cell of a data row, or empty for the separator and non-table lines. */
    private static Optional<String> keyCell(String line) {
        String row = line.strip();
        if (!row.startsWith("|") || SEPARATOR_ROW.matcher(row).matches()) {
            return Optional.empty();
        }
        int end = row.indexOf('|', 1);
        return end < 0 ? Optional.empty() : Optional.of(row.substring(1, end));
    }
}
