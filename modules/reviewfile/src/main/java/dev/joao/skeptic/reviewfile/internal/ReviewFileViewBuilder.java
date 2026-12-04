package dev.joao.skeptic.reviewfile.internal;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.reviewfile.*;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.Locale;
import java.util.regex.Pattern;

/** Builds a {@link ReviewFileView} from a {@link ReviewFile}. */
public final class ReviewFileViewBuilder {

    private static final Pattern SHA40 = Pattern.compile("^[0-9a-f]{40}$");
    private static final Pattern SEPARATOR_ROW = Pattern.compile("^\\|[\\s:|-]+\\|$");
    private static final Pattern LABEL_NOTE = Pattern.compile("\\s*\\(.*$");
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

        for (Block block : file.blocks()) {
            switch (block) {
                case MetadataBlock m -> metadata = parseMetadata(m, problems);
                case FindingBlock f -> parseFinding(f, problems).ifPresent(findings::add);
                case LogEntryBlock l -> parseLogEntry(l, problems).ifPresent(logEntries::add);
                case SectionBlock s -> {
                    if (s.heading().toLowerCase(Locale.ROOT).contains("verdict")) {
                        verdict = Optional.of(s.body().strip());
                    }
                }
                default -> {}
            }
        }

        return new ReviewFileView(metadata, findings, logEntries, verdict, problems);
    }

    private static Optional<Metadata> parseMetadata(MetadataBlock block, List<ParseProblem> problems) {
        Map<String, String> rows = block.rows();

        // PR is required
        String prStr = rows.get("PR");
        if (prStr == null) {
            problems.add(new ParseProblem(1, "Missing required metadata row: PR"));
            return Optional.empty();
        }

        // Extract PR number from "#123" or "123"
        String prNum = prStr.replaceAll("^#", "").replaceAll("[^0-9]", "");
        PrNumber pr;
        try {
            pr = PrNumber.of(Integer.parseInt(prNum));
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
                block.id().letter(),
                block.title(),
                Optional.ofNullable(fields.get("Where")),
                raised,
                Optional.ofNullable(fields.get("Status")),
                Optional.ofNullable(fields.get("What")),
                Optional.ofNullable(fields.get("Failure")),
                Optional.ofNullable(fields.get("Rule"))));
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
