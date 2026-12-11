package dev.joao.skeptic.reviewfile.internal.edit;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.SectionBlock;
import dev.joao.skeptic.reviewfile.edit.EditResult;
import dev.joao.skeptic.reviewfile.edit.InsertedFinding;
import dev.joao.skeptic.reviewfile.edit.NewFinding;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** Operations on finding blocks: insert, remove, status and severity lines. */
public final class FindingEditor {

    // "- **Raised:** 2026-01-10 · **Status:** Open": the value runs to the next "·" or the end of the line
    private static final Pattern STATUS =
            Pattern.compile("(\\*\\*Status:\\*\\*[ \\t]*)([^·\\n]*?)([ \\t]*(?:·|\\n|$))");
    private static final Pattern SEVERITY_LINE = Pattern.compile("(?m)^[ \\t]*[-*][ \\t]+\\*\\*Severity:\\*\\*.*$");
    private static final Pattern FIRST_WORD = Pattern.compile("^\\s*([A-Za-z]+)");
    private static final Pattern LINE = Pattern.compile("(?<=\n)");
    // review_lint.py's disposition_word: a qualifier starts at "(", "[", ";", an en or em dash, or a spaced hyphen
    private static final Pattern STATUS_NOTE = Pattern.compile("[(\\[;–—]|\\s-\\s");
    private static final Pattern FENCE = Pattern.compile("[ \\t]{0,3}(?:```|~~~)");
    private static final Pattern FIELD_LINE = Pattern.compile("[ \\t]*[-*][ \\t]+\\*\\*[^*\\n]+\\*\\*");
    // An indented line continues the list item above it
    private static final Pattern CONTINUATION = Pattern.compile("[ \\t]+\\S");

    private FindingEditor() {}

    public static Optional<FindingFileId> nextFreeId(ReviewFile file, Severity severity) {
        if (Blocks.tooLargeId(Blocks.text(file), severity).isPresent()) {
            return Optional.empty();
        }
        return Blocks.pr(file).map(pr -> nextFreeId(file, pr, severity));
    }

    private static FindingFileId nextFreeId(ReviewFile file, PrNumber pr, Severity severity) {
        OptionalInt max = Blocks.maxNumber(Blocks.text(file), severity);
        return new FindingFileId(pr, severity, max.orElse(0) + 1);
    }

    public static EditResult<InsertedFinding> insert(ReviewFile file, NewFinding finding) {
        List<String> problems = new ArrayList<>(textProblems(finding));
        Optional<PrNumber> pr = Blocks.pr(file);
        if (pr.isEmpty()) {
            problems.add("the metadata table has no PR row, so the new id has no PR number");
        }
        pr.flatMap(number -> otherPr(file, number))
                .ifPresent(other -> problems.add("the PR row says #" + pr.get() + ", but the file's findings use "
                        + other + "; fix the PR row first"));
        Blocks.tooLargeId(Blocks.text(file), finding.severity())
                .ifPresent(token -> problems.add(token + " has a number too large to follow, so no new "
                        + finding.severity().letter() + " id can be chosen"));
        List<Block> blocks = new ArrayList<>(file.blocks());
        Optional<Blocks.Area> area = Blocks.findingsArea(blocks);
        if (area.isEmpty()) {
            problems.add("the file has no Findings section");
        }
        if (!problems.isEmpty() || pr.isEmpty() || area.isEmpty()) {
            return EditResult.rejected(problems);
        }

        FindingFileId id = nextFreeId(file, pr.get(), finding.severity());
        place(blocks, area.get(), finding.severity(), blank -> render(id, finding, blank));
        return EditResult.applied(new InsertedFinding(new ReviewFile(blocks), id));
    }

    /** What makes a new finding's fields unfit to be written as one line each. */
    private static List<String> textProblems(NewFinding finding) {
        List<String> problems = new ArrayList<>();
        Blocks.singleLineProblem("title", finding.title()).ifPresent(problems::add);
        Blocks.singleLineProblem("Where", finding.where()).ifPresent(problems::add);
        Blocks.singleLineProblem("What", finding.what()).ifPresent(problems::add);
        Blocks.singleLineProblem("Rule", finding.rule()).ifPresent(problems::add);
        finding.failure()
                .flatMap(failure -> Blocks.singleLineProblem("Failure", failure))
                .ifPresent(problems::add);
        // Where is written before Raised and Status, so a marker in it would become the finding's Status
        Blocks.fieldMarkerProblem("Where", finding.where()).ifPresent(problems::add);
        Blocks.fieldMarkerProblem("What", finding.what()).ifPresent(problems::add);
        finding.failure()
                .flatMap(failure -> Blocks.fieldMarkerProblem("Failure", failure))
                .ifPresent(problems::add);
        Blocks.fieldMarkerProblem("Rule", finding.rule()).ifPresent(problems::add);
        if (finding.failure().isEmpty() && finding.severity() != Severity.NIT) {
            problems.add("R012: a " + Blocks.singular(finding.severity()) + " needs a Failure line");
        }
        return problems;
    }

    /**
     * Adds the block {@code make} gives, told whether to end with a blank line, at the end of the section of {@code
     * section}, creating that section in severity order when the file has none.
     */
    private static void place(
            List<Block> blocks, Blocks.Area findings, Severity section, Function<Boolean, FindingBlock> make) {
        Optional<Integer> existing = IntStream.range(findings.heading() + 1, findings.end())
                .filter(i -> Blocks.severitySection(blocks.get(i)).equals(Optional.of(section)))
                .boxed()
                .findFirst();

        if (existing.isPresent()) {
            int at = existing.get() + 1;
            while (at < findings.end() && Blocks.inSection(blocks.get(at))) {
                at++;
            }
            boolean blank = Blocks.endsWithBlankLine(blocks.get(at - 1));
            blocks.add(at, make.apply(blank));
        } else {
            // Severity sections run Blockers, Warnings, Suggestions, Nitpicks: go before the first lower one
            int at = IntStream.range(findings.heading() + 1, findings.end())
                    .filter(i -> Blocks.severitySection(blocks.get(i))
                            .filter(s -> s.compareTo(section) > 0)
                            .isPresent())
                    .findFirst()
                    .orElse(findings.end());
            boolean blank = Blocks.endsWithBlankLine(blocks.get(at - 1));
            String heading = Blocks.sectionHeading(section);
            blocks.add(at, Blocks.reparse(heading + (blank ? "\n" : ""), SectionBlock.class));
            blocks.add(at + 1, make.apply(blank));
        }
    }

    /**
     * The block {@link #insert} would write for {@code finding} under {@code id}, without a blank line after it, or why
     * its fields cannot be written as one line each.
     */
    public static EditResult<String> blockText(FindingFileId id, NewFinding finding) {
        List<String> problems = textProblems(finding);
        if (!problems.isEmpty()) {
            return EditResult.rejected(problems);
        }
        return EditResult.applied(render(id, finding, false).rawText());
    }

    /**
     * Writes a finding back under its own id from the text of its block: at the end of the section of the id's letter,
     * as R014 keeps an id under its letter for life whatever its severity now, with {@code Status: Open}. The text must
     * read as exactly one finding block with that id, and the file must have no finding with it.
     */
    public static EditResult<ReviewFile> reinsert(ReviewFile file, FindingFileId id, String block) {
        List<Block> blocks = new ArrayList<>(file.blocks());
        if (blocks.stream().anyMatch(b -> b instanceof FindingBlock f && f.id().equals(id))) {
            return EditResult.rejected("R011: finding " + id + " is already in the Findings section");
        }
        Optional<Blocks.Area> area = Blocks.findingsArea(blocks);
        if (area.isEmpty()) {
            return EditResult.rejected("the file has no Findings section");
        }
        String text = body(block);
        FindingBlock parsed;
        try {
            parsed = Blocks.reparse(text, FindingBlock.class);
        } catch (IllegalStateException notOneBlock) {
            return EditResult.rejected("the text of " + id + " does not read as one finding block");
        }
        if (!parsed.id().equals(id)) {
            return EditResult.rejected("the text of " + id + " is the block of " + parsed.id());
        }
        EditResult<FindingBlock> open = withStatus(parsed, Disposition.OPEN);
        if (!(open instanceof EditResult.Applied<FindingBlock>(FindingBlock opened))) {
            return EditResult.rejected(open.reasons());
        }
        place(
                blocks,
                area.get(),
                id.letter(),
                blank -> blank ? Blocks.reparse(opened.rawText() + "\n", FindingBlock.class) : opened);
        return EditResult.applied(new ReviewFile(blocks));
    }

    /**
     * A finding block's own text: from its heading to its last line, without the blank lines and the text written
     * after it ({@link #tail}), ending with one line break.
     */
    public static String body(String raw) {
        String core = raw.substring(0, raw.length() - tail(raw).length());
        int end = core.length();
        while (end > 0) {
            int lineStart = core.lastIndexOf('\n', end - 1) + 1;
            if (core.charAt(end - 1) == '\n') {
                end--;
            } else if (core.substring(lineStart, end).isBlank()) {
                end = lineStart;
            } else {
                break;
            }
        }
        return core.substring(0, end) + "\n";
    }

    private static FindingBlock render(FindingFileId id, NewFinding finding, boolean blank) {
        StringBuilder text = new StringBuilder()
                .append("##### ")
                .append(id)
                .append(" - ")
                .append(finding.title().strip())
                .append('\n')
                .append("- **Where:** ")
                .append(finding.where().strip())
                .append('\n')
                .append("- **Raised:** ")
                .append(finding.raised())
                .append(" · **Status:** ")
                .append(Disposition.OPEN.label())
                .append('\n')
                .append("- **What:** ")
                .append(finding.what().strip())
                .append('\n');
        finding.failure()
                .ifPresent(f -> text.append("- **Failure:** ").append(f.strip()).append('\n'));
        text.append("- **Rule:** ").append(finding.rule().strip()).append('\n');
        if (blank) {
            text.append('\n');
        }
        return Blocks.reparse(text.toString(), FindingBlock.class);
    }

    public static EditResult<ReviewFile> remove(ReviewFile file, FindingFileId id) {
        List<Block> blocks = new ArrayList<>(file.blocks());
        EditResult<Integer> found = find(blocks, id);
        if (!(found instanceof EditResult.Applied<Integer>(Integer index))) {
            return EditResult.rejected(found.reasons());
        }
        int i = index;
        // A block runs to the next heading, so text a reviewer wrote after the finding is in it: keep that
        String tail = tail(((FindingBlock) blocks.get(i)).rawText());
        blocks.remove(i);
        // A severity section left with nothing in it goes too, as the skill drops an empty heading
        if (i > 0
                && blocks.get(i - 1) instanceof SectionBlock section
                && Blocks.severitySection(section).isPresent()
                && section.body().isBlank()
                && (i == blocks.size() || !Blocks.inSection(blocks.get(i)))) {
            blocks.remove(i - 1);
            i--;
        }
        if (tail.isEmpty()) {
            return EditResult.applied(new ReviewFile(blocks));
        }
        // The kept text joins the block before it, as a fresh parse of the written file would join them
        StringBuilder text = new StringBuilder();
        blocks.subList(0, i).forEach(b -> text.append(Blocks.text(b)));
        text.append(tail);
        blocks.subList(i, blocks.size()).forEach(b -> text.append(Blocks.text(b)));
        return EditResult.applied(Blocks.reparseFile(text.toString()));
    }

    /**
     * The part of a finding block after its last field line or closing code fence, from the first non-blank
     * line on: text that was written after the finding rather than as part of it. A non-blank line right after a
     * line of the finding is a field wrapped onto an unindented line, so it is part of the finding (N12-4).
     */
    private static String tail(String raw) {
        List<String> lines = LINE.splitAsStream(raw).toList();
        int last = 0;
        boolean inFence = false;
        for (int n = 1; n < lines.size(); n++) {
            String line = lines.get(n);
            if (FENCE.matcher(line).lookingAt()) {
                inFence = !inFence;
                last = n;
            } else if (inFence
                    || FIELD_LINE.matcher(line).lookingAt()
                    || CONTINUATION.matcher(line).lookingAt()
                    // A field wrapped onto an unindented line: no blank line between, so still the finding (N12-4)
                    || (last == n - 1 && !line.isBlank())) {
                last = n;
            }
        }
        int start = last + 1;
        while (start < lines.size() && lines.get(start).isBlank()) {
            start++;
        }
        return String.join("", lines.subList(start, lines.size()));
    }

    private static Optional<PrNumber> otherPr(ReviewFile file, PrNumber pr) {
        return file.blocks().stream()
                .filter(FindingBlock.class::isInstance)
                .map(b -> ((FindingBlock) b).id().pr())
                .filter(other -> !other.equals(pr))
                .findFirst();
    }

    public static EditResult<ReviewFile> setStatus(ReviewFile file, FindingFileId id, Disposition status) {
        if (!status.keepsFindingOpen()) {
            return EditResult.rejected("R013: a finding in the Findings section is Open or Regressed, not "
                    + status.label() + "; remove the finding and log the disposition instead");
        }
        List<Block> blocks = new ArrayList<>(file.blocks());
        EditResult<Integer> found = find(blocks, id);
        if (!(found instanceof EditResult.Applied<Integer>(Integer index))) {
            return EditResult.rejected(found.reasons());
        }
        EditResult<FindingBlock> edited = withStatus((FindingBlock) blocks.get(index), status);
        if (!(edited instanceof EditResult.Applied<FindingBlock>(FindingBlock block))) {
            return EditResult.rejected(edited.reasons());
        }
        blocks.set(index, block);
        return EditResult.applied(new ReviewFile(blocks));
    }

    /** The block with its {@code Status} value set to the status's label. */
    static EditResult<FindingBlock> withStatus(FindingBlock block, Disposition status) {
        Matcher m = STATUS.matcher(block.rawText());
        if (!m.find()) {
            return EditResult.rejected("finding " + block.id() + " has no Status field to update");
        }
        String text = block.rawText().substring(0, m.start(2))
                + status.label()
                + block.rawText().substring(m.end(2));
        return EditResult.applied(Blocks.reparse(text, FindingBlock.class));
    }

    /**
     * The finding's status as a disposition, read as {@code review_lint.py}'s {@code disposition_word} reads it: the
     * text before the first {@code (}, {@code [}, {@code ;}, en or em dash or spaced hyphen, without a trailing full
     * stop or comma. So {@code Open (reduced)}, {@code Open - partially addressed} and {@code Open; narrowed} are all
     * Open, and a pass that keeps the finding Open leaves the line as the reviewer wrote it (UX1-2).
     */
    static Optional<Disposition> currentStatus(FindingBlock block) {
        return Optional.ofNullable(block.fields().get("Status")).flatMap(FindingEditor::statusWord);
    }

    /** The disposition word of a {@code Status} value, as {@link #currentStatus} reads it. */
    static Optional<Disposition> statusWord(String status) {
        String flat = status.replace("*", "").replace("`", "");
        String word = STATUS_NOTE.split(flat, 2)[0].strip();
        while (word.endsWith(".") || word.endsWith(",")) {
            word = word.substring(0, word.length() - 1);
        }
        return Disposition.fromLabel(word.strip());
    }

    /** The severity a finding has now: its {@code Severity} line if a pass changed it, else its id letter. */
    static Severity currentSeverity(FindingBlock block) {
        return Optional.ofNullable(block.fields().get("Severity"))
                .map(FIRST_WORD::matcher)
                .filter(Matcher::find)
                .flatMap(m -> Blocks.fromSingular(m.group(1)))
                .orElse(block.id().letter());
    }

    /**
     * Writes the finding's current severity as a {@code Severity} line, replacing an earlier one. The
     * block keeps its id, heading and place.
     */
    static FindingBlock withSeverity(FindingBlock block, Severity from, Severity to, LocalDate on) {
        String line = "- **Severity:** " + Blocks.singular(to) + " (changed from " + Blocks.singular(from) + " on " + on
                + ")";
        String raw = block.rawText();
        Matcher existing = SEVERITY_LINE.matcher(raw);
        String text;
        if (existing.find()) {
            text = raw.substring(0, existing.start()) + line + raw.substring(existing.end());
        } else {
            int contentEnd = raw.length();
            while (contentEnd > 0 && raw.charAt(contentEnd - 1) == '\n') {
                contentEnd--;
            }
            text = raw.substring(0, contentEnd) + "\n" + line + raw.substring(contentEnd);
        }
        return Blocks.reparse(text, FindingBlock.class);
    }

    /** The index of the one finding block with the id. */
    static EditResult<Integer> find(List<Block> blocks, FindingFileId id) {
        List<Integer> matches = IntStream.range(0, blocks.size())
                .filter(i -> blocks.get(i) instanceof FindingBlock f && f.id().equals(id))
                .boxed()
                .toList();
        if (matches.isEmpty()) {
            return EditResult.rejected("no finding " + id + " in the Findings section");
        }
        if (matches.size() > 1) {
            return EditResult.rejected("R011: finding " + id + " appears " + matches.size() + " times");
        }
        return EditResult.applied(matches.getFirst());
    }
}
