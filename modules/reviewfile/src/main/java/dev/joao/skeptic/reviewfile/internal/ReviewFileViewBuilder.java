package dev.joao.skeptic.reviewfile.internal;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.*;
import dev.joao.skeptic.reviewfile.internal.edit.FindingEditor;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Builds a {@link ReviewFileView} from a {@link ReviewFile}. */
public final class ReviewFileViewBuilder {

    private static final Pattern SHA40 = Pattern.compile("^[0-9a-f]{40}$");
    private static final Pattern SEPARATOR_ROW = Pattern.compile("^\\|[\\s:|-]+\\|$");
    private static final Pattern LABEL_NOTE = Pattern.compile("\\s*\\(.*$");
    private static final Pattern FIRST_WORD = Pattern.compile("\\s*([A-Za-z]+)");
    private static final Pattern LOGGED_CHANGE =
            Pattern.compile("\\s*Severity changed from ([A-Za-z]+) to ([A-Za-z]+)", Pattern.CASE_INSENSITIVE);
    // "Blocker (changed from Warning on 2026-02-10)", as FindingEditor writes the line
    private static final Pattern LINE_CHANGE =
            Pattern.compile("changed from ([A-Za-z]+) on (\\d{4}-\\d{2}-\\d{2})", Pattern.CASE_INSENSITIVE);
    // "#201", or "201 (stack 2 of 3)": the PR number is the number the row starts with
    private static final Pattern PR_NUMBER = Pattern.compile("^#?(\\d{1,9})(?!\\d)");
    private static final Pattern LEADING_DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}");
    // The skill writes "2026-01-09 10:00:00 +00:00"
    private static final DateTimeFormatter HEAD_COMMITTED = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx");

    private ReviewFileViewBuilder() {}

    public static ReviewFileView build(ReviewFile file) {
        List<ParseProblem> problems = new ArrayList<>();

        Optional<Metadata> metadata = Optional.empty();
        List<Finding> findings = new ArrayList<>();
        List<LogEntry> logEntries = new ArrayList<>();
        Optional<String> verdict = Optional.empty();
        Map<FindingFileId, String> withLine = new HashMap<>();

        for (Block block : file.blocks()) {
            switch (block) {
                case MetadataBlock m -> metadata = parseMetadata(m, problems);
                case FindingBlock f -> {
                    parseFinding(f, problems).ifPresent(findings::add);
                    if (severityLine(f.fields()).isPresent()) {
                        withLine.put(f.id(), f.fields().get("Severity"));
                    }
                }
                case LogEntryBlock l -> parseLogEntry(l, problems).ifPresent(logEntries::add);
                case SectionBlock s -> {
                    if (s.heading().toLowerCase(Locale.ROOT).contains("verdict")) {
                        verdict = Optional.of(s.body().strip());
                    }
                }
                default -> {}
            }
        }

        return new ReviewFileView(
                metadata, currentSeverities(findings, withLine, logEntries), logEntries, verdict, problems);
    }

    /**
     * Each finding with the severity it has now (wave M2b review, N12-3). An id keeps its letter for life, so a change
     * is read from the {@code Severity} line the editor writes ({@code Blocker (changed from Warning on <date>)}) and
     * from the log rows that record one, as the skill does ({@code Severity changed from Warning to Blocker: ...}).
     *
     * <p>The line holds as of its date. Then each row of a later entry, oldest first, changes the severity if it
     * changes it from one the finding has had (its letter, the line's, or one an earlier row gave it), so a rationale
     * that only quotes another change does not count. Without a line the rows apply from the letter. A row of the
     * line's own day does not beat it, since the order within a day is unknown, and a line with no date beats every row.
     */
    private static List<Finding> currentSeverities(
            List<Finding> findings, Map<FindingFileId, String> withLine, List<LogEntry> newestFirst) {
        return findings.stream()
                .map(f -> {
                    Severity now = currentSeverity(f, Optional.ofNullable(withLine.get(f.id())), newestFirst);
                    return now == f.severity()
                            ? f
                            : new Finding(
                                    f.id(),
                                    now,
                                    f.title(),
                                    f.where(),
                                    f.raised(),
                                    f.status(),
                                    f.what(),
                                    f.failure(),
                                    f.rule(),
                                    f.block());
                })
                .toList();
    }

    private static Severity currentSeverity(Finding f, Optional<String> line, List<LogEntry> newestFirst) {
        Severity now = f.id().letter();
        Set<Severity> had = new HashSet<>(Set.of(now));
        Optional<LocalDate> since = Optional.empty();
        Optional<Severity> stated = line.flatMap(l -> severityLine(Map.of("Severity", l)));
        if (stated.isPresent()) {
            now = stated.get();
            had.add(now);
            Matcher m = LINE_CHANGE.matcher(line.orElseThrow());
            if (!m.find()) {
                return now;
            }
            severityNamed(m.group(1)).ifPresent(had::add);
            try {
                since = Optional.of(LocalDate.parse(m.group(2)));
            } catch (DateTimeParseException e) {
                return now;
            }
        }
        // Only rows newer than the line count. Entries are newest first, so those above the entry that wrote the line,
        // the same day's included (F13-7). With no such entry found, those of a later day
        Severity onLine = now;
        int wroteAt = since.flatMap(day -> writer(f, onLine, day, newestFirst)).orElse(-1);
        List<LogEntry> oldestFirst = new ArrayList<>(newestFirst);
        Collections.reverse(oldestFirst);
        for (int i = 0; i < oldestFirst.size(); i++) {
            LogEntry entry = oldestFirst.get(i);
            int position = newestFirst.size() - 1 - i;
            if (since.isPresent()
                    && (wroteAt >= 0 ? position >= wroteAt : !entry.date().isAfter(since.get()))) {
                continue;
            }
            for (DispositionRow row : entry.dispositions()) {
                if (!row.id().equals(f.id())) {
                    continue;
                }
                Matcher m = LOGGED_CHANGE.matcher(row.rationale());
                if (!m.lookingAt()) {
                    continue;
                }
                Optional<Severity> from = severityNamed(m.group(1));
                Optional<Severity> to = severityNamed(m.group(2));
                if (from.isPresent() && to.isPresent() && had.contains(from.get())) {
                    now = to.get();
                    had.add(now);
                }
            }
        }
        return now;
    }

    /**
     * The position in {@code newestFirst} of the entry that wrote the finding's {@code Severity} line: the newest entry
     * of the line's day with a row for the finding that changes its severity to the one the line states.
     */
    private static Optional<Integer> writer(Finding f, Severity stated, LocalDate day, List<LogEntry> newestFirst) {
        for (int i = 0; i < newestFirst.size(); i++) {
            LogEntry entry = newestFirst.get(i);
            if (!entry.date().equals(day)) {
                continue;
            }
            for (DispositionRow row : entry.dispositions()) {
                Matcher m = LOGGED_CHANGE.matcher(row.rationale());
                if (row.id().equals(f.id())
                        && m.lookingAt()
                        && severityNamed(m.group(2)).equals(Optional.of(stated))) {
                    return Optional.of(i);
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<Severity> severityNamed(String word) {
        return switch (word.toLowerCase(Locale.ROOT)) {
            case "blocker" -> Optional.of(Severity.BLOCKER);
            case "warning" -> Optional.of(Severity.WARNING);
            case "suggestion" -> Optional.of(Severity.SUGGESTION);
            case "nitpick", "nit" -> Optional.of(Severity.NIT);
            default -> Optional.empty();
        };
    }

    private static Optional<Metadata> parseMetadata(MetadataBlock block, List<ParseProblem> problems) {
        Map<String, String> rows = block.rows();

        // PR is required
        String prStr = rows.get("PR");
        if (prStr == null) {
            problems.add(new ParseProblem(1, "Missing required metadata row: PR"));
            return Optional.empty();
        }

        Matcher prNum = PR_NUMBER.matcher(prStr.strip());
        PrNumber pr;
        try {
            if (!prNum.find()) {
                throw new IllegalArgumentException("no leading number");
            }
            pr = PrNumber.of(Integer.parseInt(prNum.group(1)));
        } catch (IllegalArgumentException e) {
            problems.add(new ParseProblem(1, "Invalid PR number: " + prStr));
            return Optional.empty();
        }

        // Reviewed at head is required
        String reviewedAtHead = rows.get("Reviewed at head");
        if (reviewedAtHead == null || !SHA40.matcher(reviewedAtHead).matches()) {
            problems.add(new ParseProblem(1, "Missing or invalid 'Reviewed at head': " + reviewedAtHead));
            return Optional.empty();
        }

        // Parse optional fields
        Optional<OffsetDateTime> headCommitted = parseDateTime(rows.getOrDefault("Head committed", ""), problems);
        Optional<LocalDate> reviewPerformed = parseDate(rows.getOrDefault("Review performed", ""), problems);
        Optional<LocalDate> skillVersion = parseDate(rows.getOrDefault("Skill version", ""), problems);

        return Optional.of(new Metadata(
                pr,
                reviewedAtHead,
                headCommitted,
                Optional.ofNullable(rows.get("Base branch")),
                Optional.ofNullable(rows.get("Base SHA")),
                Optional.ofNullable(rows.get("Stack position")),
                reviewPerformed,
                skillVersion,
                Optional.ofNullable(rows.get("Verdict"))));
    }

    private static Optional<Finding> parseFinding(FindingBlock block, List<ParseProblem> problems) {
        Map<String, String> fields = block.fields();

        // Extract raised date
        // "2026-01-10" or "2026-01-10, initial review at `abc`": the date leads
        String raisedText = fields.getOrDefault("Raised", "");
        var leadingDate = LEADING_DATE.matcher(raisedText);
        Optional<LocalDate> raised = parseDate(leadingDate.find() ? leadingDate.group() : raisedText, problems);

        return Optional.of(new Finding(
                block.id(),
                severityLine(fields).orElse(block.id().letter()),
                block.title(),
                Optional.ofNullable(fields.get("Where")),
                raised,
                Optional.ofNullable(fields.get("Status")),
                Optional.ofNullable(fields.get("What")),
                Optional.ofNullable(fields.get("Failure")),
                Optional.ofNullable(fields.get("Rule")),
                Optional.of(FindingEditor.body(block.rawText()))));
    }

    /** The severity a {@code - **Severity:** Blocker (changed from Warning on ...)} line names. */
    private static Optional<Severity> severityLine(Map<String, String> fields) {
        return Optional.ofNullable(fields.get("Severity"))
                .map(FIRST_WORD::matcher)
                .filter(Matcher::lookingAt)
                .flatMap(m -> severityNamed(m.group(1)));
    }

    private static Optional<LogEntry> parseLogEntry(LogEntryBlock block, List<ParseProblem> problems) {
        // Parse disposition table from the log entry's raw text
        List<DispositionRow> dispositions = new ArrayList<>();
        parseDispositionRows(block.rawText(), dispositions, problems);

        return Optional.of(
                new LogEntry(block.date(), block.kind(), block.sha(), block.skill(), block.verdict(), dispositions));
    }

    private static void parseDispositionRows(
            String text, List<DispositionRow> dispositions, List<ParseProblem> problems) {
        int[] lineNum = {1}; // Track line number for error reporting
        text.lines().forEach(line -> {
            String trimmed = line.strip();
            if (!trimmed.startsWith("|") || SEPARATOR_ROW.matcher(trimmed).matches()) {
                lineNum[0]++;
                return;
            }

            // Simple table row parsing: | ID | Disposition | Rationale |
            // Split manually to avoid ErrorProne StringSplitter warning
            List<String> cells = new ArrayList<>();
            int start = 0;
            int pos;
            while ((pos = trimmed.indexOf('|', start)) != -1) {
                cells.add(trimmed.substring(start, pos));
                start = pos + 1;
            }
            cells.add(trimmed.substring(start));

            if (cells.size() >= 4) {
                String id = cells.get(1).strip();
                String dispStr = cells.get(2).strip();
                String rationale = cells.get(3).strip();

                Optional<FindingFileId> findingId = FindingFileId.parse(id);
                if (findingId.isEmpty()) {
                    // Skip header rows (like "ID" header), but report problems for malformed IDs that look like they
                    // should be valid
                    if (!id.equalsIgnoreCase("ID") && !id.isEmpty()) {
                        problems.add(new ParseProblem(lineNum[0], "Malformed finding ID: " + id));
                    }
                    lineNum[0]++;
                    return;
                }

                // Parse disposition
                // Real files bold the label or add a note: "**Fixed**", "Open *", "Open (reduced)"
                String label = LABEL_NOTE
                        .matcher(dispStr.replace("*", "").replace("`", ""))
                        .replaceAll("")
                        .strip();
                Optional<Disposition> disp = Disposition.fromLabel(label);
                if (disp.isEmpty()) {
                    // Report unknown dispositions
                    problems.add(new ParseProblem(lineNum[0], "Unknown disposition: " + dispStr));
                    lineNum[0]++;
                    return;
                }

                dispositions.add(new DispositionRow(findingId.get(), disp.get(), rationale));
            }
            lineNum[0]++;
        });
    }

    private static Optional<LocalDate> parseDate(String value, List<ParseProblem> problems) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }

        try {
            return Optional.of(LocalDate.parse(value));
        } catch (DateTimeParseException e) {
            problems.add(new ParseProblem(1, "Invalid date: " + value));
            return Optional.empty();
        }
    }

    private static Optional<OffsetDateTime> parseDateTime(String value, List<ParseProblem> problems) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }

        try {
            return Optional.of(OffsetDateTime.parse(value.strip(), HEAD_COMMITTED));
        } catch (DateTimeParseException skillFormatFailed) {
            // fall through to ISO
        }
        try {
            return Optional.of(OffsetDateTime.parse(value.strip()));
        } catch (DateTimeParseException e) {
            problems.add(new ParseProblem(1, "Invalid date-time: " + value));
            return Optional.empty();
        }
    }
}
