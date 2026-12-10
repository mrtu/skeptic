package dev.joao.skeptic.reviewfile.internal.edit;

import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.LogEntryBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.SectionBlock;
import dev.joao.skeptic.reviewfile.edit.EditResult;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import dev.joao.skeptic.reviewfile.edit.LogRow;
import dev.joao.skeptic.reviewfile.edit.NewLogEntry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Appends a Review log entry, newest first, after checking the rules {@code review_lint.py} applies to the
 * newest entry: a row for every id (R022), a rationale for every row (R025), the Findings section agreeing
 * with the Open and Regressed rows (R024), dates newest first (R021) and ids that keep their letter
 * (R041). Severity changes carried by rows are applied to their finding blocks, and so is each Open or
 * Regressed row's status.
 */
public final class LogEntryAppender {

    private static final Pattern LINE_BREAK = Pattern.compile("\\R");

    private LogEntryAppender() {}

    public static NavigableSet<FindingFileId> idsNeedingRows(ReviewFile file) {
        NavigableSet<FindingFileId> ids = new TreeSet<>();
        Blocks.ids(Blocks.text(file)).forEach(id -> FindingFileId.parse(id).ifPresent(ids::add));
        return ids;
    }

    public static EditResult<ReviewFile> append(ReviewFile file, NewLogEntry entry) {
        List<Block> blocks = new ArrayList<>(file.blocks());
        List<String> problems = new ArrayList<>();
        checkOpening(entry.opening(), problems);
        checkOrder(blocks, entry, problems);

        // R022 asks for a row per id. A file that never raised an id has no row to give, so its entry has no table
        // (UX1-1): the linter, at the promotion, is the judge of whether it accepts that

        String before = Blocks.text(file);
        NavigableSet<String> known = Blocks.ids(before);
        Map<String, LogRow> rows = new HashMap<>();
        for (LogRow row : entry.rows()) {
            String id = row.id().toString();
            if (rows.putIfAbsent(id, row) != null) {
                problems.add("R022: " + id + " has more than one row");
            }
            if (!known.contains(id)) {
                // A row cannot introduce an id: a new finding is inserted first, and an id never changes
                // letter (R041), so an id the file has never mentioned is a mistake
                problems.add("R041: " + id + " is not in the file; insert a new finding before logging it");
            }
            if (row.rationale().isBlank()) {
                problems.add("R025: " + id + " has an empty rationale");
            } else if (row.rationale().indexOf('|') >= 0
                    || LINE_BREAK.matcher(row.rationale()).find()) {
                problems.add(id + " has a rationale with '|' or a line break, which would break the table");
            }
        }

        // R022 counts every id-shaped token in the file, the new entry's own text included
        NavigableSet<String> needed = new TreeSet<>(known);
        needed.addAll(Blocks.ids(entry.opening()));
        entry.rows().forEach(r -> needed.addAll(Blocks.ids(r.rationale())));
        NavigableSet<String> missing = new TreeSet<>(needed);
        missing.removeAll(rows.keySet());
        if (!missing.isEmpty()) {
            problems.add("R022: no row for " + String.join(", ", missing));
        }

        Map<FindingFileId, Integer> findings = findingIndexes(blocks, problems);
        checkFindingsAgree(findings, entry, problems);
        applyStatuses(blocks, findings, entry, problems);
        Map<FindingFileId, Severity> previousSeverity = new HashMap<>();
        // The severity each finding has now, as the view reads it from its line and the log (N12-3)
        Map<FindingFileId, Severity> current = new HashMap<>();
        file.buildView().findings().forEach(f -> current.put(f.id(), f.severity()));
        applySeverityChanges(blocks, findings, entry, current, previousSeverity, problems);
        if (!problems.isEmpty()) {
            return EditResult.rejected(problems);
        }

        int at = insertionPoint(blocks);
        blocks.add(at, render(entry, previousSeverity));
        return EditResult.applied(new ReviewFile(blocks));
    }

    private static void checkOpening(String opening, List<String> problems) {
        if (opening.isBlank()) {
            problems.add("the entry needs an opening line saying what moved since the last pass");
            return;
        }
        for (String line : LINE_BREAK.split(opening.strip(), -1)) {
            String s = line.strip();
            if (s.startsWith("|") || s.startsWith("#")) {
                problems.add("the opening must be prose: a line starting with '|' or '#' would be read as a"
                        + " table row or a heading");
                return;
            }
        }
    }

    private static void checkOrder(List<Block> blocks, NewLogEntry entry, List<String> problems) {
        Optional<LogEntryBlock> newest = blocks.stream()
                .filter(LogEntryBlock.class::isInstance)
                .map(LogEntryBlock.class::cast)
                .findFirst();
        if (newest.isPresent() && entry.kind() == LogEntryKind.INITIAL_REVIEW) {
            problems.add("an initial review must be the first log entry, and this file already has one");
        }
        newest.filter(n -> entry.date().isBefore(n.date()))
                .ifPresent(n -> problems.add("R021: the entry is dated " + entry.date()
                        + ", before the newest entry of " + n.date() + "; entries are newest first"));
    }

    private static Map<FindingFileId, Integer> findingIndexes(List<Block> blocks, List<String> problems) {
        Map<FindingFileId, Integer> findings = new HashMap<>();
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i) instanceof FindingBlock f && findings.putIfAbsent(f.id(), i) != null) {
                problems.add("R011: finding " + f.id() + " appears more than once");
            }
        }
        return findings;
    }

    /** R024: the Findings section holds exactly the ids whose row is Open or Regressed. */
    private static void checkFindingsAgree(
            Map<FindingFileId, Integer> findings, NewLogEntry entry, List<String> problems) {
        for (LogRow row : entry.rows()) {
            boolean open = row.disposition().keepsFindingOpen();
            boolean listed = findings.containsKey(row.id());
            if (open && !listed) {
                problems.add("R024: " + row.id() + " is " + row.disposition().label()
                        + " but has no block in the Findings section");
            } else if (!open && listed) {
                problems.add("R024: " + row.id() + " is " + row.disposition().label()
                        + " but is still in the Findings section; remove its block first");
            }
        }
    }

    /**
     * A listed finding's {@code Status} line says what its newest row says: a Regressed row on an Open block,
     * or the reverse, would leave the view and the log disagreeing. A block that already agrees is untouched.
     */
    private static void applyStatuses(
            List<Block> blocks, Map<FindingFileId, Integer> findings, NewLogEntry entry, List<String> problems) {
        for (LogRow row : entry.rows()) {
            Integer index = findings.get(row.id());
            if (index == null || !row.disposition().keepsFindingOpen()) {
                continue;
            }
            FindingBlock block = (FindingBlock) blocks.get(index);
            if (FindingEditor.currentStatus(block).equals(Optional.of(row.disposition()))) {
                continue;
            }
            EditResult<FindingBlock> edited = FindingEditor.withStatus(block, row.disposition());
            if (edited instanceof EditResult.Applied<FindingBlock>(FindingBlock set)) {
                blocks.set(index, set);
            } else {
                problems.addAll(edited.reasons());
            }
        }
    }

    private static void applySeverityChanges(
            List<Block> blocks,
            Map<FindingFileId, Integer> findings,
            NewLogEntry entry,
            Map<FindingFileId, Severity> current,
            Map<FindingFileId, Severity> previousSeverity,
            List<String> problems) {
        for (LogRow row : entry.rows()) {
            if (row.newSeverity().isEmpty()) {
                continue;
            }
            Severity to = row.newSeverity().get();
            Integer index = findings.get(row.id());
            if (index == null || !row.disposition().keepsFindingOpen()) {
                problems.add(row.id() + " changes severity, so it must stay in the Findings section as Open or"
                        + " Regressed");
                continue;
            }
            FindingBlock block = (FindingBlock) blocks.get(index);
            Severity from = current.getOrDefault(row.id(), FindingEditor.currentSeverity(block));
            if (from == to) {
                problems.add(row.id() + " is already a " + Blocks.singular(to));
                continue;
            }
            previousSeverity.put(row.id(), from);
            blocks.set(index, FindingEditor.withSeverity(block, from, to, entry.date()));
        }
    }

    /** Right after the Review log heading, so the new entry is the newest. A missing log section is created. */
    private static int insertionPoint(List<Block> blocks) {
        for (int i = 0; i < blocks.size(); i++) {
            if (Blocks.isReviewLog(blocks.get(i))) {
                return i + 1;
            }
        }
        int at = Blocks.findingsArea(blocks).map(Blocks.Area::end).orElse(-1);
        if (at < 0) {
            at = blocks.size();
            for (int i = 0; i < blocks.size(); i++) {
                if (Blocks.isNotVerifiedOrVerdict(blocks.get(i))) {
                    at = i;
                    break;
                }
            }
        }
        boolean blank = at == 0 || Blocks.endsWithBlankLine(blocks.get(at - 1));
        blocks.add(at, Blocks.reparse("## Review log\n" + (blank ? "\n" : ""), SectionBlock.class));
        return at + 1;
    }

    private static LogEntryBlock render(NewLogEntry entry, Map<FindingFileId, Severity> previousSeverity) {
        StringBuilder text = new StringBuilder()
                .append("### ")
                .append(entry.date())
                .append(" - ")
                .append(entry.kind().label())
                .append(" @ `")
                .append(entry.head().shortHex())
                .append("` (skill ")
                .append(entry.skillVersion())
                .append(") - ")
                .append(entry.verdict().label())
                .append("\n\n")
                .append(entry.opening().strip())
                .append("\n\n");
        if (entry.rows().isEmpty()) {
            return Blocks.reparse(text.toString(), LogEntryBlock.class);
        }
        text.append("| ID | Disposition | Rationale |\n").append("|---|---|---|\n");
        for (LogRow row : entry.rows()) {
            String rationale = row.rationale().strip();
            Optional<Severity> from = Optional.ofNullable(previousSeverity.get(row.id()));
            if (from.isPresent() && row.newSeverity().isPresent()) {
                rationale = "Severity changed from " + Blocks.singular(from.get()) + " to "
                        + Blocks.singular(row.newSeverity().get()) + ": " + rationale;
            }
            text.append("| ")
                    .append(row.id())
                    .append(" | ")
                    .append(row.disposition().label())
                    .append(" | ")
                    .append(rationale)
                    .append(" |\n");
        }
        text.append('\n');
        return Blocks.reparse(text.toString(), LogEntryBlock.class);
    }
}
