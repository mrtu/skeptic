package dev.joao.skeptic.workflows.internal.carry;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.reviewfile.DispositionRow;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.LogEntryBlock;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.reviewfile.edit.EditResult;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import dev.joao.skeptic.reviewfile.edit.LogRow;
import dev.joao.skeptic.reviewfile.edit.NewLogEntry;
import dev.joao.skeptic.reviewfile.edit.ReviewFileEditor;
import dev.joao.skeptic.reviewfile.edit.Verdict;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The review file carried forward to a rebase-only head (UX §3.3 step 2), built with the review file editor: the
 * metadata's {@code Reviewed at head}, {@code Head committed} and {@code Base SHA} set to the new head, then one
 * {@code human pass} log entry with a row per id that keeps its disposition. No other block changes, so the writer
 * reproduces every other block byte for byte.
 */
public final class CarriedFile {
    /** The rationale of every row starts with it, which also tells a carried entry from any other. */
    public static final String RATIONALE_START = "Carried forward: rebase only";

    /** {@code Head committed} as the skill writes it, for example {@code 2026-01-13 10:00:00 +00:00}. */
    static final DateTimeFormatter HEAD_COMMITTED = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx");

    // "Open (reduced)", "Regressed - the bound was removed": the lint reads the first word, as the export does
    private static final Pattern DISPOSITION_WORD = Pattern.compile("[(\\[;–—]|\\s-\\s");

    private CarriedFile() {}

    /** What to carry the file to. */
    public record Target(CommitSha from, CommitSha to, CommitSha mergeBase, OffsetDateTime headCommitted) {}

    /** The carried file, or why it could not be built. */
    public sealed interface Built {
        record Carried(ReviewFile file, int rows) implements Built {}

        record Refused(List<String> reasons) implements Built {
            public Refused {
                reasons = List.copyOf(reasons);
            }
        }
    }

    /** The rationale of each row: {@code rebase_check.sh} found the same changes between the two heads. */
    public static String rationale(CommitSha from, CommitSha to) {
        return RATIONALE_START + " (rebase_check.sh found the same changes, `" + short7(from) + "` → `" + short7(to)
                + "`)";
    }

    /**
     * Carries {@code file} from {@code target.from()} to {@code target.to()}, dated {@code today} or the newest entry's
     * date when that is later (R021).
     */
    public static Built carry(ReviewFile file, Target target, LocalDate today) {
        ReviewFileView view = file.buildView();
        Optional<Metadata> metadata = view.metadata();
        if (metadata.isEmpty()) {
            return refused("the review file has no metadata table");
        }
        List<String> problems = new ArrayList<>();
        Optional<Verdict> verdict = metadata.get().verdict().flatMap(CarriedFile::verdict);
        if (verdict.isEmpty()) {
            problems.add("the metadata Verdict is not one of Approve, Request Changes, Needs Discussion");
        }
        Optional<LocalDate> skill = metadata.get()
                .skillVersion()
                .or(() -> view.logEntries().stream().findFirst().map(LogEntry::skillVersion));
        if (skill.isEmpty()) {
            problems.add("the metadata has no Skill version");
        }

        ReviewFile edited = file;
        edited = apply(ReviewFileEditor.setReviewedAtHead(edited, target.to()), edited, problems);
        edited = apply(
                ReviewFileEditor.setMetadataRow(
                        edited, "Head committed", HEAD_COMMITTED.format(target.headCommitted())),
                edited,
                problems);
        edited = apply(ReviewFileEditor.setBaseSha(edited, target.mergeBase()), edited, problems);

        Map<FindingFileId, Finding> inFindings = new LinkedHashMap<>();
        view.findings().forEach(f -> inFindings.put(f.id(), f));
        String rationale = rationale(target.from(), target.to());
        List<LogRow> rows = new ArrayList<>();
        for (FindingFileId id : ReviewFileEditor.idsNeedingRows(edited)) {
            Optional<Disposition> kept = inFindings.containsKey(id)
                    ? Optional.of(inFindings(inFindings.get(id)))
                    : latest(view.logEntries(), id);
            if (kept.isEmpty()) {
                problems.add("no earlier disposition for " + id + " to carry forward");
                continue;
            }
            rows.add(LogRow.of(id, kept.get(), rationale));
        }
        // The pass is never dated before the new head was committed, in the head's own zone as the linter reads
        // "Head committed" (R004: the review cannot predate the code it reviewed). A head committed after midnight
        // east of UTC is a day ahead of today in UTC (wave UXb review, F24-1)
        LocalDate committed = target.headCommitted().toLocalDate();
        LocalDate earliest = committed.isAfter(today) ? committed : today;
        // Entries are newest first (R021): a pass is never dated before the newest one
        LocalDate date = view.logEntries().stream()
                .map(LogEntry::date)
                .filter(d -> d.isAfter(earliest))
                .findFirst()
                .orElse(earliest);
        // The pass is performed on its own date, so "Review performed" is never before "Head committed" either
        if (metadata.get().reviewPerformed().isPresent()) {
            edited = apply(
                    ReviewFileEditor.setMetadataRow(edited, "Review performed", date.toString()), edited, problems);
        }
        if (!problems.isEmpty() || verdict.isEmpty() || skill.isEmpty()) {
            return new Built.Refused(problems);
        }
        NewLogEntry entry = new NewLogEntry(
                date,
                LogEntryKind.HUMAN_PASS,
                target.to(),
                skill.get(),
                verdict.get(),
                OPENING_START + " `"
                        + short7(target.from()) + "` and `" + short7(target.to())
                        + (rows.isEmpty()
                                ? "`, and the review raised no finding id to carry. No code was reviewed in this pass."
                                : "`, so every finding keeps its disposition. No code was reviewed in this pass."),
                rows);
        EditResult<ReviewFile> logged = ReviewFileEditor.appendLogEntry(edited, entry);
        if (logged instanceof EditResult.Applied<ReviewFile>(ReviewFile done)) {
            return new Built.Carried(done, rows.size());
        }
        return new Built.Refused(logged.reasons());
    }

    /**
     * Whether the newest log entry is the {@code human pass} a carry forward to {@code head} writes: a file promoted by
     * a carry that stopped before it recorded the promotion, or carried by another job. Every row has the carried
     * rationale, and an entry with no row (a review that raised no id, UX1-1) has the carried opening.
     */
    public static boolean isCarriedTo(ReviewFile file, CommitSha head) {
        ReviewFileView view = file.buildView();
        if (view.logEntries().isEmpty()) {
            return false;
        }
        LogEntry newest = view.logEntries().getFirst();
        if (!newest.kind().strip().equals(LogEntryKind.HUMAN_PASS.label())
                || !head.hex().startsWith(newest.sha().replace("`", "").strip())) {
            return false;
        }
        if (newest.dispositions().isEmpty()) {
            return newestEntryText(file).map(t -> t.contains(OPENING_START)).orElse(false);
        }
        return newest.dispositions().stream().allMatch(r -> r.rationale().startsWith(RATIONALE_START));
    }

    /** The seven-character head a carried newest entry was carried from, as its opening names it. */
    public static Optional<String> carriedFrom(ReviewFile file) {
        return newestEntryText(file)
                .map(CARRIED_FROM::matcher)
                .filter(Matcher::find)
                .map(m -> m.group(1));
    }

    private static Optional<String> newestEntryText(ReviewFile file) {
        return file.blocks().stream()
                .filter(LogEntryBlock.class::isInstance)
                .map(b -> ((LogEntryBlock) b).rawText())
                .findFirst();
    }

    /** The opening of every carried entry starts with it. */
    static final String OPENING_START = "Carried forward with no AI: rebase_check.sh found the same changes between";

    private static final Pattern CARRIED_FROM = Pattern.compile("between `([0-9a-f]{7})` and `");

    /** The seven-character form of a commit that UX §3.3 and the brief name in the rationale. */
    public static String short7(CommitSha sha) {
        return sha.hex().substring(0, 7);
    }

    private static Built refused(String reason) {
        return new Built.Refused(List.of(reason));
    }

    private static ReviewFile apply(EditResult<ReviewFile> result, ReviewFile before, List<String> problems) {
        if (result instanceof EditResult.Applied<ReviewFile>(ReviewFile value)) {
            return value;
        }
        problems.addAll(result.reasons());
        return before;
    }

    /** A finding in the Findings section: Open or Regressed, qualifiers dropped as the lint does. */
    static Disposition inFindings(Finding finding) {
        String word = finding.status()
                .map(s -> DISPOSITION_WORD
                        .split(s.replace("*", "").replace("`", ""), 2)[0]
                        .strip()
                        .replaceAll("[.,]+$", ""))
                .orElse("Open");
        return Disposition.fromLabel(word).filter(Disposition::keepsFindingOpen).orElse(Disposition.OPEN);
    }

    /** The newest disposition the log gives the id, for an id no longer in the Findings section. */
    static Optional<Disposition> latest(List<LogEntry> newestFirst, FindingFileId id) {
        for (LogEntry entry : newestFirst) {
            for (DispositionRow row : entry.dispositions()) {
                if (row.id().equals(id)) {
                    return Optional.of(row.disposition());
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<Verdict> verdict(String text) {
        String flat = text.replace("*", "").replace("`", "").strip();
        return Arrays.stream(Verdict.values())
                .filter(v -> v.label().equals(flat))
                .findFirst();
    }
}
