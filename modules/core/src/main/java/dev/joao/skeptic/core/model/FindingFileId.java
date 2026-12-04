package dev.joao.skeptic.core.model;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The id a finding carries in the review file, e.g. {@code 18163-W1}. The letter is the severity the
 * finding had when the id was assigned. Ids are never renumbered, so a later severity change does not
 * change the letter.
 */
public record FindingFileId(PrNumber pr, Severity letter, int n) implements Comparable<FindingFileId> {
    private static final Pattern FORMAT = Pattern.compile("(\\d+)-([BWSN])(\\d+)");

    public FindingFileId {
        Checks.require(n >= 1, "finding number must be positive: " + n);
    }

    public static Optional<FindingFileId> parse(String text) {
        var m = FORMAT.matcher(text);
        if (!m.matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new FindingFileId(
                    PrNumber.of(Integer.parseInt(m.group(1))),
                    Severity.fromLetter(m.group(2).charAt(0)).orElseThrow(),
                    Integer.parseInt(m.group(3))));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @Override
    public int compareTo(FindingFileId other) {
        int c = Integer.compare(pr.value(), other.pr.value());
        if (c == 0) {
            c = letter.compareTo(other.letter);
        }
        return c != 0 ? c : Integer.compare(n, other.n);
    }

    @Override
    public String toString() {
        return pr + "-" + letter.letter() + n;
    }
}
