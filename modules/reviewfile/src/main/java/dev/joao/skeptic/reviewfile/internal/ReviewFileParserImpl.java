package dev.joao.skeptic.reviewfile.internal;

import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.reviewfile.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Implementation of {@link ReviewFileParser}. */
public final class ReviewFileParserImpl implements ReviewFileParser {

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern FINDING_HEADING = Pattern.compile("^(#+)\\s*(\\S+)\\s*[-–—]\\s*(.*)$");
    private static final Pattern LOG_ENTRY = Pattern.compile("^###\\s+(?<date>\\d{4}-\\d{2}-\\d{2})\\s*[-–—]\\s*"
            + "(?<kind>[^@]+)\\s*@\\s*`(?<sha>[0-9a-f]{6,40})`\\s*"
            + "\\(skill\\s+(?<skill>\\d{4}-\\d{2}-\\d{2})\\)\\s*[-–—]\\s*"
            + "(?<verdict>.+?)\\s*$");
    private static final Pattern FIELD = Pattern.compile("^\\s*[-*]\\s+\\*\\*([^:*]+):?\\*\\*\\s*(.*)$");
    // One line can hold several fields: "- **Raised:** 2026-01-10 · **Status:** Open"
    private static final Pattern FIELD_MARKER = Pattern.compile("\\*\\*([A-Za-z][A-Za-z ]*):\\*\\*");
    private static final Pattern FIELD_SEPARATOR = Pattern.compile("[\\s·,-]+$");

    /**
     * A code fence: three or more backticks or tildes, indented by anything (a fence inside a list item is indented
     * too). Lines inside one are text, never a heading or a table (wave UXa review, UX5-7).
     */
    private static final Pattern FENCE = Pattern.compile("^\\s*(`{3,}|~{3,}).*$");

    /** Sections whose body keeps its own sub-headings: their text is prose, never findings or log entries. */
    private static final Pattern PROSE_SECTION = Pattern.compile("(?i)#{1,6}\\s*(summary|verdict)\\s*");

    /**
     * A heading that ends a fence left open: a finding heading, or a level 1 or 2 heading naming a section the linter
     * reads (wave UXb review, F25-1). The linter matches headings on every line, fenced or not.
     */
    private static final Pattern FENCE_BOUNDARY = Pattern.compile(
            "^(?:#####(?!#)\\s*\\S+\\s*[-–—].*|#{1,2}\\s+[*_`\\s]*(?i:summary|findings|review log|not verified|verdict)\\b.*)$");

    /**
     * For each line, whether it is a fence or inside a fenced block, and so text, never a heading or a table. A fence is
     * honoured only when it closes before the next {@link #FENCE_BOUNDARY}: one left open, or closed only after a
     * finding or a section, is a line of text, so it never swallows the rest of a file the linter passes (wave UXb
     * review, F25-1).
     */
    static boolean[] fenced(String[] lines, int lineCount) {
        boolean[] fenced = new boolean[lineCount];
        // An opener found unclosed before the boundary at index unclosedUntil: a later opener with the same character
        // and at least its length cannot close there either, so the scan is not repeated (linear in the lines)
        char unclosedChar = 0;
        int unclosedLength = Integer.MAX_VALUE;
        int unclosedUntil = -1;
        int i = 0;
        while (i < lineCount) {
            Matcher m = FENCE.matcher(lines[i]);
            if (!m.matches()) {
                i++;
                continue;
            }
            String open = m.group(1);
            char c = open.charAt(0);
            if (i < unclosedUntil && c == unclosedChar && open.length() >= unclosedLength) {
                i++;
                continue;
            }
            int close = -1;
            int j = i + 1;
            for (; j < lineCount; j++) {
                if (FENCE_BOUNDARY.matcher(lines[j]).matches()) {
                    break;
                }
                String closer = lines[j].strip();
                if (closer.length() >= open.length() && closer.chars().allMatch(ch -> ch == c)) {
                    close = j;
                    break;
                }
            }
            if (close < 0) {
                unclosedChar = c;
                unclosedLength = open.length();
                unclosedUntil = j;
                i++;
                continue;
            }
            for (int k = i; k <= close; k++) {
                fenced[k] = true;
            }
            i = close + 1;
        }
        return fenced;
    }

    @Override
    public ParseResult parse(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        return parseText(text);
    }

    @Override
    public ParseResult parse(Path path) {
        try {
            byte[] bytes = Files.readAllBytes(path);
            return parse(bytes);
        } catch (IOException e) {
            return ParseResult.failure(List.of(new ParseProblem(1, "Failed to read file: " + e.getMessage())));
        }
    }

    private ParseResult parseText(String text) {
        List<ParseProblem> problems = new ArrayList<>();
        List<Block> blocks = new ArrayList<>();

        //  Split on newlines, preserving structure
        String[] lines = text.split("\n", -1);

        // If text ends with \n, the last element will be empty - we can skip it
        boolean trailingNewline = text.endsWith("\n");
        int lineCount = trailingNewline && lines.length > 0 && lines[lines.length - 1].isEmpty()
                ? lines.length - 1
                : lines.length;

        boolean[] fenced = fenced(lines, lineCount);
        int i = 0;

        while (i < lineCount) {
            String line = lines[i];

            // Check if this is a table row (metadata or disposition table)
            if (line.strip().startsWith("|") && !blocks.isEmpty()) {
                // This might be a metadata table or disposition table
                StringBuilder tableText = new StringBuilder();
                Map<String, String> rows = new LinkedHashMap<>();

                // Collect all table rows
                while (i < lineCount && lines[i].strip().startsWith("|")) {
                    String row = lines[i];
                    tableText.append(row).append("\n");

                    // Parse data rows (not separator rows)
                    if (!isSeparatorRow(row)) {
                        String[] cells = splitTableRow(row);
                        if (cells.length >= 2) {
                            String key = stripMarkdown(cells[0].strip());
                            String value = stripMarkdown(cells[1].strip());
                            if (!key.isEmpty() && !key.equalsIgnoreCase("Review metadata")) {
                                rows.put(key, value);
                            }
                        }
                    }
                    i++;
                }

                // If the table has metadata keys, treat it as metadata block
                if (rows.containsKey("PR") || rows.containsKey("Verdict")) {
                    blocks.add(new MetadataBlock(tableText.toString(), rows));
                } else {
                    // Otherwise it's an unknown table
                    blocks.add(new UnknownBlock(tableText.toString()));
                }
                continue;
            }

            Matcher headingMatcher = HEADING.matcher(line);

            if (headingMatcher.matches()) {
                int level = headingMatcher.group(1).length();

                // Level 1: title
                if (level == 1) {
                    blocks.add(new TitleBlock(line + "\n"));
                    i++;
                    continue;
                }

                // Level 5: finding (check before log entry to avoid being absorbed by sections)
                Matcher findingMatcher = FINDING_HEADING.matcher(line);
                if (level == 5 && findingMatcher.matches()) {
                    String idText = findingMatcher.group(2);
                    String title = findingMatcher.group(3);
                    Optional<FindingFileId> id = FindingFileId.parse(idText);

                    int lineNum = i + 1;
                    StringBuilder rawText = new StringBuilder(line).append("\n");
                    Map<String, String> fields = new LinkedHashMap<>();
                    i++;

                    // Collect finding body until next heading outside a code fence
                    while (i < lineCount) {
                        String bodyLine = lines[i];
                        Matcher nextHeading = HEADING.matcher(bodyLine);
                        if (!fenced[i] && nextHeading.matches()) {
                            break;
                        }
                        rawText.append(bodyLine).append("\n");

                        // Extract fields
                        if (FIELD.matcher(bodyLine).matches()) {
                            putFields(bodyLine, fields);
                        }

                        i++;
                    }

                    if (id.isPresent()) {
                        blocks.add(new FindingBlock(id.get(), rawText.toString(), title, fields));
                    } else {
                        problems.add(new ParseProblem(lineNum, "Invalid finding ID: " + idText));
                        blocks.add(new UnknownBlock(rawText.toString()));
                    }
                    continue;
                }

                // Level 3: log entry
                Matcher logMatcher = LOG_ENTRY.matcher(line);
                if (level == 3 && logMatcher.matches()) {
                    int lineNum = i + 1;
                    StringBuilder rawText = new StringBuilder(line).append("\n");
                    i++;

                    // Collect the log entry body until the next heading of level <= 3 outside a code fence
                    while (i < lineCount) {
                        String bodyLine = lines[i];
                        Matcher nextHeading = HEADING.matcher(bodyLine);
                        if (!fenced[i]
                                && nextHeading.matches()
                                && nextHeading.group(1).length() <= 3) {
                            break;
                        }
                        rawText.append(bodyLine).append("\n");
                        i++;
                    }

                    try {
                        LocalDate date = LocalDate.parse(logMatcher.group("date"));
                        String kind = logMatcher.group("kind").strip();
                        String sha = logMatcher.group("sha");
                        LocalDate skill = LocalDate.parse(logMatcher.group("skill"));
                        String verdict = logMatcher.group("verdict").strip();

                        blocks.add(new LogEntryBlock(rawText.toString(), date, kind, sha, skill, verdict));
                    } catch (DateTimeParseException e) {
                        problems.add(new ParseProblem(lineNum, "Invalid date in log entry: " + e.getMessage()));
                        blocks.add(new UnknownBlock(rawText.toString()));
                    }
                    continue;
                }

                // Generic section
                StringBuilder sectionText = new StringBuilder(line).append("\n");
                i++;

                // Blocks are flat: a section's body ends at the next heading of any level outside a code fence.
                // Nesting by level would swallow the findings under "## Findings" and the log entries under
                // "## Review log". The Summary and the Verdict are prose: a deeper heading in them is theirs
                boolean prose = PROSE_SECTION.matcher(line.strip()).matches();
                while (i < lineCount) {
                    String bodyLine = lines[i];
                    Matcher nextHeading = HEADING.matcher(bodyLine);
                    // A deeper heading is the prose section's own, unless it starts another Summary or Verdict
                    boolean own = prose
                            && nextHeading.matches()
                            && nextHeading.group(1).length() > level
                            && !PROSE_SECTION.matcher(bodyLine.strip()).matches();
                    if (!fenced[i] && nextHeading.matches() && !own) {
                        break;
                    }
                    sectionText.append(bodyLine).append("\n");
                    i++;
                }

                blocks.add(new SectionBlock(line + "\n", sectionText.substring((line + "\n").length())));
                continue;
            }

            // Not a heading - collect as unknown until next heading or table outside a code fence
            StringBuilder unknownText = new StringBuilder(line).append("\n");
            i++;

            while (i < lineCount) {
                String nextLine = lines[i];
                if (!fenced[i]
                        && (HEADING.matcher(nextLine).matches()
                                || nextLine.strip().startsWith("|"))) {
                    break;
                }
                unknownText.append(nextLine).append("\n");
                i++;
            }

            blocks.add(new UnknownBlock(unknownText.toString()));
        }

        ReviewFile file = new ReviewFile(blocks);
        return problems.isEmpty() ? ParseResult.success(file) : ParseResult.withWarnings(file, problems);
    }

    private void putFields(String line, Map<String, String> fields) {
        Matcher marker = FIELD_MARKER.matcher(line);
        String key = null;
        int valueStart = 0;
        while (marker.find()) {
            if (key != null) {
                putField(fields, key, line.substring(valueStart, marker.start()));
            }
            key = marker.group(1).strip();
            valueStart = marker.end();
        }
        if (key != null) {
            putField(fields, key, line.substring(valueStart));
        }
    }

    private void putField(Map<String, String> fields, String key, String rawValue) {
        String value = FIELD_SEPARATOR.matcher(rawValue).replaceAll("");
        fields.putIfAbsent(key, stripMarkdown(value));
    }

    private boolean isSeparatorRow(String row) {
        return row.matches("\\s*\\|[\\s:|-]+\\|\\s*");
    }

    private String[] splitTableRow(String row) {
        String stripped = row.strip();
        if (stripped.startsWith("|")) {
            stripped = stripped.substring(1);
        }
        if (stripped.endsWith("|")) {
            stripped = stripped.substring(0, stripped.length() - 1);
        }
        return stripped.split("\\|", -1);
    }

    private String stripMarkdown(String text) {
        // Remove backticks
        text = text.replace("`", "");
        // Remove bold
        text = text.replace("**", "");
        // Remove links [text](url)
        text = text.replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1");
        return text.strip();
    }
}
