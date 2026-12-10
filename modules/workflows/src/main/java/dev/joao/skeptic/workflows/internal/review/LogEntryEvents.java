package dev.joao.skeptic.workflows.internal.review;

import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.workflows.text.UntrustedText;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Records which Review log entries a job wrote, so the review history pairs the job with exactly those rather than a
 * guess by kind, day and head (wave UXa review, UX3-4). The review, carry-forward and export handlers call it once the
 * file is written, under the PR writer lock.
 *
 * <p>One {@value #TYPE} event per entry the written file has beyond the file before it, oldest first. Its summary
 * ({@link #summary}) is the entry's heading, date (ISO), kind and sha, and its position: how many entries the log held
 * once it was written, so the entry's place counted from the oldest. No detail: the contract's {@code JobEvent.detail}
 * is a trace step, and the UI's trace reads every detail as one. Entries are only ever added on top, so the
 * place tells two entries with the same heading apart. The kind and the head come from a file the agent or a person
 * wrote: they are cleaned and cut like any untrusted text.
 */
public final class LogEntryEvents {
    /** The event type, which the app's review history reads. */
    public static final String TYPE = "review-log-entry";

    /** The most entries one write records: a review, an export and a carry each write one. */
    static final int MAX_ENTRIES = 5;

    /** The longest kind kept, in code points. */
    static final int KIND_LIMIT = 64;

    /** The longest head kept, in code points: a full commit id. */
    static final int SHA_LIMIT = 40;

    private static final System.Logger log = System.getLogger(LogEntryEvents.class.getName());

    private LogEntryEvents() {}

    /**
     * Emits an event for each entry {@code after} has beyond {@code before}. Never throws: a file that cannot be read
     * as a review file records nothing, and the history falls back to its guess.
     *
     * @param before the file before the write, empty for a first review
     * @param after the file as written
     */
    public static void emitWritten(JobEvents events, JobId job, Optional<byte[]> before, byte[] after) {
        try {
            emit(
                    events,
                    job,
                    before.map(LogEntryEvents::entries).map(List::size).orElse(0),
                    entries(after));
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "Could not record the log entries " + job + " wrote", e);
        }
    }

    /**
     * Emits an event for the newest entry of {@code after} only: an export completed after a restart, whose file before
     * is gone. Never throws.
     */
    public static void emitNewest(JobEvents events, JobId job, byte[] after) {
        try {
            List<LogEntry> written = entries(after);
            emit(events, job, Math.max(0, written.size() - 1), written);
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "Could not record the log entry " + job + " wrote", e);
        }
    }

    /** One event for each of the newest entries of {@code written} beyond the {@code held} it had before, oldest first. */
    private static void emit(JobEvents events, JobId job, int held, List<LogEntry> written) {
        // Every caller wrote an entry: the newest at least, also when the writer did not keep the entries before it
        int added = Math.min(Math.max(written.size() - held, Math.min(1, written.size())), MAX_ENTRIES);
        // Newest first in the file: the oldest new entry is at added - 1
        for (int i = added - 1; i >= 0; i--) {
            emitEntry(events, job, written.get(i), written.size() - i);
        }
    }

    /** The parsed log, newest first, empty when the bytes are not a review file. */
    static List<LogEntry> entries(byte[] bytes) {
        return ReviewFileParser.create()
                .parse(bytes)
                .file()
                .map(ReviewFile::buildView)
                .map(v -> v.logEntries())
                .orElse(List.of());
    }

    private static void emitEntry(JobEvents events, JobId job, LogEntry entry, int position) {
        String kind = UntrustedText.line(entry.kind(), KIND_LIMIT);
        String sha = NOT_HEX.matcher(entry.sha()).replaceAll("");
        if (kind.isEmpty() || sha.isEmpty()) {
            return;
        }
        events.emit(
                job, TYPE, summary(entry.date(), kind, sha.substring(0, Math.min(sha.length(), SHA_LIMIT)), position));
    }

    /**
     * The event's summary, which is the record itself: {@code <date> <kind> @ <sha>, entry <position> of the log}. The
     * contract types {@code JobEvent.detail} as a trace step, so the heading is not a detail. The sha is hex only and
     * the kind one cleaned line, so a reader that anchors on the last {@code " @ "} reads it back exactly.
     */
    public static String summary(LocalDate date, String kind, String sha, int position) {
        return date + " " + kind + " @ " + sha + ", entry " + position + " of the log";
    }

    private static final Pattern NOT_HEX = Pattern.compile("[^0-9a-fA-F]");
}
