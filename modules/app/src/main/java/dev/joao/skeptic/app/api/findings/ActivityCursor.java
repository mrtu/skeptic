package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where a page of a PR's activity ends (THR §4.3, contract {@code Activity.next}): the last item's time in milliseconds,
 * its type and its id. Items are ordered newest first by time, at one millisecond a review run before the events, then
 * by id, so the order is total and a page that follows a cursor never repeats nor skips an item, however many events
 * arrive meanwhile: new ones are newer than any cursor.
 *
 * @param millis the item's time, milliseconds since the epoch
 * @param run whether the item is a review run, else a finding's event
 * @param id the event id, or the run's own key
 */
record ActivityCursor(long millis, boolean run, String id) {
    private static final Pattern FORMAT = Pattern.compile("(\\d{1,15})\\.([ER])\\.([0-9A-Za-z:_-]{1,160})");

    /** Crockford's base32, the ULID alphabet. */
    private static final String ULID_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    static ActivityCursor parse(String text) {
        Matcher m = FORMAT.matcher(text);
        if (!m.matches()) {
            throw ApiProblems.badRequest("before must be the next of an earlier page");
        }
        return new ActivityCursor(Long.parseLong(m.group(1)), m.group(2).equals("R"), m.group(3));
    }

    String format() {
        return millis + "." + (run ? "R" : "E") + "." + id;
    }

    /** Whether an item comes after this cursor, newest first: older, or at the same time and later in the order. */
    boolean before(long otherMillis, boolean otherRun, String otherId) {
        if (otherMillis != millis) {
            return otherMillis < millis;
        }
        if (otherRun != run) {
            // At one millisecond a run comes first, then the events
            return !otherRun;
        }
        return otherId.compareTo(id) < 0;
    }

    /**
     * The event id below which every event comes after this cursor: the cursor's own event, or for a run every event
     * of its millisecond and older, as a ULID just past that millisecond.
     */
    Optional<String> eventsBefore() {
        return Optional.of(run ? ulidFloor(millis + 1) : id);
    }

    /** The smallest ULID of a millisecond. */
    static String ulidFloor(long millis) {
        char[] out = new char[26];
        long t = millis;
        for (int i = 9; i >= 0; i--) {
            out[i] = ULID_ALPHABET.charAt((int) (t & 31));
            t >>>= 5;
        }
        for (int i = 10; i < 26; i++) {
            out[i] = '0';
        }
        return new String(out);
    }

    static long millis(Instant at) {
        return at.toEpochMilli();
    }
}
