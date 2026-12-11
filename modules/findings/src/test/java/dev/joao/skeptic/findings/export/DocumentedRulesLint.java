package dev.joao.skeptic.findings.export;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.DispositionRow;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The {@code review_lint.py} rules an export can break, as the skill documents them, with {@code human pass} accepted
 * as skill edit 2 (SKL-2, DESIGN §7.9) says: the same row rules as {@code re-review}. Unit tests lint a human pass with
 * it until the real lint accepts the kind. Counts every call, and the files it saw.
 */
public final class DocumentedRulesLint implements ExportLint {
    private static final Pattern ID = Pattern.compile("\\b(\\d{3,6})-([BWSN])(\\d+)\\b");
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern FINDING = Pattern.compile("^#{4,6}\\s+((\\d{3,6})-([BWSN])\\d+)\\b");
    private static final Set<String> KINDS = Set.of("initial review", "re-review", "human pass");

    final List<String> seen = new ArrayList<>();

    @Override
    public LintResult lint(Path file, PrNumber pr, LocalDate skillVersion, Optional<Path> previous) {
        String text = read(file);
        seen.add(text);
        List<LintViolation> v = check(text, pr);
        previous.ifPresent(p -> history(read(p), text, v));
        return v.isEmpty() ? LintResult.passed("ok") : LintResult.failed(v, v.toString());
    }

    public static List<LintViolation> check(String text, PrNumber pr) {
        List<LintViolation> v = new ArrayList<>();
        ReviewFile file = ReviewFileParser.create()
                .parse(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .file()
                .orElseThrow();
        ReviewFileView view = file.buildView();
        if (!text.contains("## Not verified")) {
            v.add(LintViolation.of("R030", "no Not verified section"));
        }
        Map<String, FindingBlock> findings = new HashMap<>();
        for (Block b : file.blocks()) {
            if (b instanceof FindingBlock f) {
                if (findings.put(f.id().toString(), f) != null) {
                    v.add(LintViolation.of("R011", "duplicate " + f.id()));
                }
                if (f.id().pr().value() != pr.value()) {
                    v.add(LintViolation.of("R010", f.id() + " carries another PR"));
                }
                for (String field : List.of("Where", "Raised", "Status", "What", "Rule")) {
                    if (!f.fields().containsKey(field)) {
                        v.add(LintViolation.of("R012", f.id() + " has no " + field));
                    }
                }
                if (f.id().letter() != Severity.NIT && !f.fields().containsKey("Failure")) {
                    v.add(LintViolation.of("R012", f.id() + " has no Failure"));
                }
                String status = f.fields().getOrDefault("Status", "").strip();
                if (!status.startsWith("Open") && !status.startsWith("Regressed")) {
                    v.add(LintViolation.of("R013", f.id() + " has Status " + status));
                }
            }
        }
        sections(text, v);
        List<LogEntry> log = view.logEntries();
        if (log.isEmpty()) {
            v.add(LintViolation.of("R020", "no log entry"));
            return v;
        }
        for (LogEntry e : log) {
            if (!KINDS.contains(e.kind().strip())) {
                v.add(LintViolation.of("R020", "log entry kind " + e.kind()));
            }
        }
        for (int i = 1; i < log.size(); i++) {
            if (log.get(i).date().isAfter(log.get(i - 1).date())) {
                v.add(LintViolation.of("R021", "entries are not newest first"));
            }
        }
        Map<String, Disposition> newest = new HashMap<>();
        for (DispositionRow row : log.getFirst().dispositions()) {
            if (newest.put(row.id().toString(), row.disposition()) != null) {
                v.add(LintViolation.of("R022", row.id() + " has two rows"));
            }
            if (row.rationale().isBlank()) {
                v.add(LintViolation.of("R025", row.id() + " has an empty rationale"));
            }
        }
        for (String id : ids(text)) {
            if (!newest.containsKey(id)) {
                v.add(LintViolation.of("R022", "no row for " + id));
            }
        }
        newest.forEach((id, d) -> {
            if (d.keepsFindingOpen() != findings.containsKey(id)) {
                v.add(LintViolation.of(
                        "R024", id + " is " + d.label() + " and in Findings: " + findings.containsKey(id)));
            }
        });
        return v;
    }

    /**
     * R014: a finding sits under the severity heading of its id's letter, which it keeps for life, as {@code
     * review_lint.py} reads it: a heading of level 3 or more that starts with Blockers, Warnings, Suggestions or
     * Nitpicks opens the section, up to the Review log.
     */
    private static void sections(String text, List<LintViolation> v) {
        Optional<Character> section = Optional.empty();
        for (String line : text.split("\n", -1)) {
            Matcher heading = HEADING.matcher(line);
            if (!heading.matches()) {
                continue;
            }
            if (heading.group(2).strip().toLowerCase(java.util.Locale.ROOT).startsWith("review log")) {
                return;
            }
            Optional<Character> severity = severitySection(heading.group(2));
            if (severity.isPresent() && heading.group(1).length() >= 3) {
                section = severity;
                continue;
            }
            Matcher id = FINDING.matcher(line);
            if (id.lookingAt()) {
                char letter = id.group(3).charAt(0);
                if (section.isEmpty()) {
                    v.add(LintViolation.of("R014", id.group(1) + " is not under a severity heading"));
                } else if (section.get() != letter) {
                    v.add(LintViolation.of(
                            "R014", id.group(1) + " sits under " + section.get() + " but its id says " + letter));
                }
            }
        }
    }

    private static Optional<Character> severitySection(String heading) {
        String flat = heading.replace("*", "").strip().toLowerCase(java.util.Locale.ROOT);
        for (String s : List.of("Blockers", "Warnings", "Suggestions", "Nitpicks")) {
            if (flat.startsWith(s.toLowerCase(java.util.Locale.ROOT))) {
                return Optional.of(s.charAt(0));
            }
        }
        return Optional.empty();
    }

    private static void history(String previous, String now, List<LintViolation> v) {
        Set<String> before = ids(previous);
        Set<String> after = ids(now);
        for (String id : before) {
            if (!after.contains(id)) {
                v.add(LintViolation.of("R040", id + " is gone"));
            }
        }
        Map<String, Integer> max = new HashMap<>();
        for (String id : before) {
            Matcher m = ID.matcher(id);
            if (m.matches()) {
                max.merge(m.group(2), Integer.parseInt(m.group(3)), Math::max);
            }
        }
        for (String id : after) {
            Matcher m = ID.matcher(id);
            if (!before.contains(id)
                    && m.matches()
                    && Integer.parseInt(m.group(3)) <= max.getOrDefault(m.group(2), 0)) {
                v.add(LintViolation.of("R042", id + " reuses a number"));
            }
        }
    }

    static Set<String> ids(String text) {
        Set<String> ids = new TreeSet<>();
        Matcher m = ID.matcher(text);
        while (m.find()) {
            ids.add(m.group());
        }
        return ids;
    }

    private static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
