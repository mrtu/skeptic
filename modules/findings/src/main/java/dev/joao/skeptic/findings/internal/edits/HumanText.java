package dev.joao.skeptic.findings.internal.edits;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdits;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks of the text a user types, before it is stored (wave M2a review, X-1, X-3, R3-4, R3-5). Every value is written
 * into the review file as one line, so it must read back as exactly that value.
 */
public final class HumanText {
    // review_lint.py ID_RE: every id-shaped token in the file needs a row in the newest log entry (R022)
    private static final Pattern FILE_ID = Pattern.compile("\\b(\\d{3,6})-[BWSN]\\d+\\b");
    private static final Pattern LINE_BREAK = Pattern.compile("\\R");
    private static final Pattern CONTROL = Pattern.compile("\\p{Cc}");
    // "**Status:**", and the lint's FIELD_RE also reads its known fields without the colon: "**Status**"
    private static final Pattern FIELD_MARKER = Pattern.compile(
            "\\*\\*[^*\\n]*:\\s*\\*\\*|\\*\\*\\s*(?i:where|raised|status|what|failure|rule|fix|evidence|severity)\\s*\\*\\*");

    /** What separates two fields on one line, such as {@code **Raised:** ... · **Status:** Open}. */
    static final char FIELD_SEPARATOR = '·';

    private HumanText() {}

    /** Adds the problems of one single-line value to {@code problems}. */
    static void checkLine(String name, String value, int max, List<String> problems) {
        if (value.isBlank()) {
            problems.add(name + " is blank");
            return;
        }
        int length = value.codePointCount(0, value.length());
        if (length > max) {
            problems.add(name + " is longer than " + max + " characters: it has " + length);
        }
        if (LINE_BREAK.matcher(value).find()) {
            problems.add(name + " must be one line");
        } else if (CONTROL.matcher(value).find()) {
            problems.add(name + " has a control character");
        }
        if (FIELD_MARKER.matcher(value).find()) {
            problems.add(name + " has a field marker such as **Status:**, which would read as another field");
        }
    }

    /**
     * {@link #checkLine} for the value of a {@code **Field:**}: a field runs to the next {@code ·} on its line, as the
     * lint reads it, so a value with one would not read back as itself (wave M2b review, E-4).
     */
    static void checkField(String name, String value, List<String> problems) {
        checkLine(name, value, PendingEdits.FIELD_MAX, problems);
        if (value.indexOf(FIELD_SEPARATOR) >= 0) {
            problems.add(name + " has a " + FIELD_SEPARATOR
                    + ", which ends a field in the review file, so the rest would read as something else");
        }
    }

    static void checkText(FindingText text, List<String> problems) {
        checkLine("the title", text.title(), PendingEdits.TITLE_MAX, problems);
        checkField("Where", text.where(), problems);
        checkField("What", text.what(), problems);
        text.failure().ifPresent(v -> checkField("Failure", v, problems));
        checkField("Rule", text.rule(), problems);
    }

    /**
     * Finding ids in the text that are another PR's, or this PR's but unknown. The lint wants a log row for every
     * id-shaped token in the file (R022), and an export can only give one to an id the PR has.
     */
    static void checkIds(PrNumber pr, String text, Set<String> known, List<String> problems) {
        Matcher m = FILE_ID.matcher(text);
        Set<String> bad = new TreeSet<>();
        while (m.find()) {
            String id = m.group();
            if (!m.group(1).equals(String.valueOf(pr.value()))) {
                bad.add(id + " is a finding of another PR");
            } else if (!known.contains(id)) {
                bad.add(id + " is not a finding of this PR");
            }
        }
        bad.forEach(b -> problems.add(b + ": the review file would need a log row for it"));
    }

    /** Whether the text has an id-shaped token at all, so the known ids are worth reading. */
    static boolean hasIds(String text) {
        return FILE_ID.matcher(text).find();
    }
}
