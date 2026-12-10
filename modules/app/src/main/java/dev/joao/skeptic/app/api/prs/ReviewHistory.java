package dev.joao.skeptic.app.api.prs;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.reviewfile.DispositionRow;
import dev.joao.skeptic.reviewfile.LogEntry;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A PR's review history (UX §1.1, P1): Skeptic's REVIEW, EXPORT and CARRY_FORWARD jobs merged with the review file's
 * Review log, newest first. A log entry no job wrote (a manual run, an entry another tool wrote) is a
 * {@code FILE_LOG} row, and a job and the entry it wrote are one row. Text from the file is untrusted and passed
 * through as data, cut to the contract's lengths.
 *
 * <p>A job that recorded the headings of the entries it wrote ({@link Recorded#wrote}) is paired with exactly those.
 * Any other job wrote an entry when it succeeded (or, for a review, promoted its file and then ended otherwise), the
 * entry is of its kind (a review writes {@code initial review} or {@code re-review}, an export or a carry forward
 * {@code human pass}) and is dated within a day of the job (the file holds dates only, written in whatever zone the
 * writer ran). A review's entry must also name the job's head, the head it recorded when its row has none. A carry
 * forward's entry names the head it carried to, its job's head, so for it the head decides between candidates. An
 * export writes the reviewed head, which is the job's only while the PR has not moved, so exports are paired after the
 * reviews and carries, and never take an entry one of those wrote (wave UXa review, UX3-4). Jobs are paired oldest first, each with the oldest entry that fits, so
 * repeated runs pair in order. A review that exported pending edits first wrote that export's {@code human pass}
 * too, just before its own entry: it is part of the review's row, not a run of its own.
 */
public final class ReviewHistory {

    /** The contract's limit on verdict and context text. */
    static final int MAX_TEXT = 2_000;

    /** Job types that are review runs. */
    static final Set<JobType> RUN_TYPES = Set.of(JobType.REVIEW, JobType.EXPORT, JobType.CARRY_FORWARD);

    private static final Pattern HEAD = Pattern.compile("[0-9a-f]{7,40}");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ReviewHistory() {}

    /**
     * The job event a run that writes the review file emits for each Review log entry it wrote, with the entry's
     * heading as its detail ({@code date}, {@code kind}, {@code sha}) and, when known, {@code position}: how many
     * entries the log held once it was written, so the entry's place counted from the oldest. Entries are only ever
     * added on top, so the place tells two entries with the same heading apart. The history pairs a job with exactly
     * these.
     */
    public static final String LOG_ENTRY_EVENT = "review-log-entry";

    /**
     * A Review log entry's heading, as a job recorded it.
     *
     * @param kind as written, such as {@code re-review}
     * @param sha the abbreviated head the entry names
     * @param position the entry's place in the log counted from the oldest, 1 for the first entry ever written
     */
    public record Heading(LocalDate date, String kind, String sha, Optional<Integer> position) {

        /** A heading with no recorded place. */
        public Heading(LocalDate date, String kind, String sha) {
            this(date, kind, sha, Optional.empty());
        }

        /** Whether the entry has this heading: the same day, kind and head, ignoring case and spacing. */
        boolean names(LogEntry entry) {
            String a = sha.strip().toLowerCase(Locale.ROOT);
            String b = entry.sha().strip().toLowerCase(Locale.ROOT);
            return entry.date().equals(date)
                    && entry.kind().strip().equalsIgnoreCase(kind.strip())
                    && !a.isEmpty()
                    && !b.isEmpty()
                    && (a.startsWith(b) || b.startsWith(a));
        }
    }

    /**
     * What Skeptic recorded of a run beyond its job row.
     *
     * @param head the head a REVIEW job reviewed when its row names none (a job queued before UX3-1's fix)
     * @param promoted a REVIEW promoted its file, so it wrote its entry whatever it ended with
     * @param exportedFirst a REVIEW exported pending edits before it ran, so it also wrote that {@code human pass}
     * @param wrote the headings of the entries the job wrote, in the order written, empty when not recorded
     */
    public record Recorded(Optional<String> head, boolean promoted, boolean exportedFirst, List<Heading> wrote) {
        public static final Recorded NOTHING = new Recorded(Optional.empty(), false, false, List.of());

        public Recorded {
            wrote = List.copyOf(wrote);
        }
    }

    /** The contract's {@code ReviewVerdict}. {@code text} is untrusted. */
    public record VerdictJson(String text, String kind) {}

    /** The contract's {@code ReviewRun}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record ReviewRunJson(
            String kind,
            String source,
            String date,
            Optional<String> head,
            Optional<String> job,
            Optional<String> status,
            Optional<String> model,
            Optional<String> effort,
            Optional<BigDecimal> costUsd,
            Optional<Integer> turns,
            Optional<VerdictJson> verdict,
            Optional<String> context,
            Optional<Map<String, Integer>> findings) {}

    /**
     * The verdict as written, and what it means: {@code Approve} is APPROVE, {@code Request changes} or {@code Changes
     * requested} REQUEST_CHANGES, {@code Comment} COMMENT, ignoring case, surrounding space and Markdown emphasis and a
     * final full stop. Anything else is OTHER with its text. Empty for blank text.
     */
    public static Optional<VerdictJson> verdict(String text) {
        String normalised = text.replace("*", "")
                .replace("_", "")
                .strip()
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ");
        if (normalised.endsWith(".")) {
            normalised = normalised.substring(0, normalised.length() - 1).strip();
        }
        if (normalised.isEmpty()) {
            return Optional.empty();
        }
        String kind = switch (normalised) {
            case "approve" -> "APPROVE";
            case "request changes", "changes requested" -> "REQUEST_CHANGES";
            case "comment" -> "COMMENT";
            default -> "OTHER";
        };
        return Optional.of(new VerdictJson(cut(text.strip()), kind));
    }

    /**
     * The history, newest first: by day, Skeptic's jobs before log entries of the same day (whose time is unknown),
     * jobs by start time, entries in the file's order.
     *
     * @param jobs the PR's jobs, of any type: only REVIEW, EXPORT and CARRY_FORWARD are runs
     * @param log the review file's Review log, newest first
     */
    public static List<ReviewRunJson> rows(List<Job> jobs, List<LogEntry> log) {
        return rows(jobs, log, job -> Recorded.NOTHING);
    }

    /**
     * The history, with what Skeptic recorded of each run.
     *
     * @param recorded what was recorded of a job, {@link Recorded#NOTHING} when nothing was
     */
    public static List<ReviewRunJson> rows(List<Job> jobs, List<LogEntry> log, Function<Job, Recorded> recorded) {
        List<Job> runs = jobs.stream()
                .filter(j -> RUN_TYPES.contains(j.type()))
                .sorted(Comparator.comparing(Job::created).thenComparing(j -> j.id().value()))
                .toList();
        Pairs pairs = pair(runs, log, recorded);
        List<Row> rows = new ArrayList<>();
        for (Job job : runs) {
            Optional<Integer> own = Optional.ofNullable(pairs.own().get(job));
            rows.add(new Row(
                    day(at(job)), Optional.of(job), own.map(log::get), own.orElse(-1), head(job, recorded.apply(job))));
        }
        for (int i = 0; i < log.size(); i++) {
            if (!pairs.taken().contains(i) && logKind(log.get(i).kind()).isPresent()) {
                rows.add(new Row(log.get(i).date(), Optional.empty(), Optional.of(log.get(i)), i, Optional.empty()));
            }
        }
        rows.sort(NEWEST_FIRST);

        // Oldest first, to tell a first review from a re-review when no log entry says which
        List<ReviewRunJson> out = new ArrayList<>();
        boolean reviewedBefore = false;
        for (Row row : rows.reversed()) {
            out.add(row.json(reviewedBefore));
            reviewedBefore |= row.job().isEmpty() || row.job().get().status() == JobStatus.SUCCEEDED;
        }
        return List.copyOf(out.reversed());
    }

    /** A row before it is written: a job, an entry, or a job and the entry it wrote. */
    private record Row(
            LocalDate day, Optional<Job> job, Optional<LogEntry> entry, int fileOrder, Optional<String> jobHead) {
        Optional<Instant> time() {
            return job.map(ReviewHistory::at);
        }

        ReviewRunJson json(boolean reviewedBefore) {
            LogEntry e = entry.orElse(null);
            if (job.isEmpty() && e != null) {
                return new ReviewRunJson(
                        logKind(e.kind()).orElseThrow(),
                        "FILE_LOG",
                        e.date().toString(),
                        head(e.sha()),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        verdict(e.verdict()),
                        Optional.empty(),
                        Optional.of(openFindings(e.dispositions())));
            }
            Job j = job.orElseThrow();
            return new ReviewRunJson(
                    kind(j, entry, reviewedBefore),
                    "SKEPTIC",
                    at(j).toString(),
                    jobHead.flatMap(ReviewHistory::head),
                    Optional.of(j.id().value()),
                    Optional.of(j.status().name()),
                    j.model(),
                    j.effort(),
                    j.cost().filter(c -> c.signum() >= 0),
                    j.turns().isPresent() ? Optional.of(j.turns().getAsInt()) : Optional.empty(),
                    entry.flatMap(en -> verdict(en.verdict())),
                    j.type() == JobType.REVIEW ? context(j.params()) : Optional.empty(),
                    entry.map(en -> openFindings(en.dispositions())));
        }
    }

    private static final Comparator<Row> NEWEST_FIRST = Comparator.comparing(Row::day)
            .reversed()
            .thenComparing(r -> r.job().isEmpty())
            .thenComparing(r -> r.time().orElse(Instant.MIN), Comparator.reverseOrder())
            .thenComparing(Row::fileOrder)
            .thenComparing(r -> r.job().map(j -> j.id().value()).orElse(""), Comparator.reverseOrder());

    /** A job's kind: a carry forward and an export by type, a review by the entry it wrote, else by what came before. */
    static String kind(Job job, Optional<LogEntry> entry, boolean reviewedBefore) {
        return switch (job.type()) {
            case CARRY_FORWARD -> "CARRY_FORWARD";
            case EXPORT -> "HUMAN_PASS";
            default -> entry.flatMap(e -> logKind(e.kind())).orElse(reviewedBefore ? "RE_REVIEW" : "INITIAL");
        };
    }

    /** A log entry's kind, empty for one that is no review pass (such as a severity change). */
    static Optional<String> logKind(String kind) {
        return switch (kind.strip().toLowerCase(Locale.ROOT)) {
            case "initial review" -> Optional.of("INITIAL");
            case "re-review" -> Optional.of("RE_REVIEW");
            case "human pass" -> Optional.of("HUMAN_PASS");
            default -> Optional.empty();
        };
    }

    /** The head a job ran at: its row's, else the one it recorded. */
    static Optional<String> head(Job job, Recorded recorded) {
        return job.headSha().filter(h -> !h.isBlank()).or(recorded::head);
    }

    /**
     * Which entries the jobs wrote.
     *
     * @param own each job's own entry, the one its row shows, as an index into the log
     * @param taken every entry a job wrote: its own, and a review's export before it
     */
    record Pairs(Map<Job, Integer> own, Set<Integer> taken) {}

    /** Which entries each job wrote, see the class comment. */
    static Pairs pair(List<Job> runsOldestFirst, List<LogEntry> log, Function<Job, Recorded> recorded) {
        Map<Job, Integer> own = new LinkedHashMap<>();
        Set<Integer> taken = new HashSet<>();
        // What a job recorded is certain: those first, so a guess never takes an entry a job named
        for (Job job : runsOldestFirst) {
            List<Heading> wrote = recorded.apply(job).wrote();
            if (wrote.isEmpty()) {
                continue;
            }
            for (Heading heading : wrote) {
                int found = -1;
                if (heading.position().isPresent()) {
                    int at = log.size() - heading.position().get();
                    if (at >= 0 && at < log.size() && !taken.contains(at) && heading.names(log.get(at))) {
                        found = at;
                    }
                }
                for (int i = log.size() - 1; i >= 0 && found < 0; i--) {
                    if (!taken.contains(i) && heading.names(log.get(i))) {
                        found = i;
                    }
                }
                if (found < 0) {
                    continue;
                }
                taken.add(found);
                boolean isOwn = job.type() != JobType.REVIEW
                        || logKind(log.get(found).kind())
                                .filter(k -> !k.equals("HUMAN_PASS"))
                                .isPresent();
                // A review's own entry is its first that is not its export's human pass. A carry or an export that
                // exported first wrote only human passes, its own the last (FIX-27)
                if (isOwn && (!own.containsKey(job) || job.type() != JobType.REVIEW)) {
                    own.put(job, found);
                }
            }
        }
        // Then the guesses: reviews and carries, which name their head, before exports, which do not
        for (boolean exports : new boolean[] {false, true}) {
            for (Job job : runsOldestFirst) {
                Recorded facts = recorded.apply(job);
                if (!facts.wrote().isEmpty()
                        || (job.type() == JobType.EXPORT) != exports
                        || !wroteAnEntry(job, facts)) {
                    continue;
                }
                int best = guess(job, head(job, facts), log, taken);
                if (best < 0) {
                    continue;
                }
                own.put(job, best);
                taken.add(best);
                if (job.type() == JobType.REVIEW && facts.exportedFirst()) {
                    int before = best + 1;
                    if (before < log.size()
                            && !taken.contains(before)
                            && writes(JobType.EXPORT, log.get(before).kind())
                            && Math.abs(ChronoUnit.DAYS.between(log.get(before).date(), day(at(job)))) <= 1) {
                        taken.add(before);
                    }
                }
            }
        }
        return new Pairs(own, taken);
    }

    /** Whether a job can have written an entry: it succeeded, or it is a review that promoted its file. */
    private static boolean wroteAnEntry(Job job, Recorded facts) {
        return job.status() == JobStatus.SUCCEEDED || (job.type() == JobType.REVIEW && facts.promoted());
    }

    /**
     * The free entry a job most likely wrote, -1 for none: one naming its head over one that does not, then the nearest
     * day, then the oldest.
     */
    private static int guess(Job job, Optional<String> head, List<LogEntry> log, Set<Integer> taken) {
        LocalDate day = day(at(job));
        int best = -1;
        int bestScore = Integer.MAX_VALUE;
        for (int i = log.size() - 1; i >= 0; i--) {
            LogEntry e = log.get(i);
            if (taken.contains(i) || !writes(job.type(), e.kind())) {
                continue;
            }
            long days = Math.abs(ChronoUnit.DAYS.between(e.date(), day));
            boolean named = head.map(h -> names(h, e.sha())).orElse(false);
            if (days > 1 || (job.type() == JobType.REVIEW && !named)) {
                continue;
            }
            int score = (named ? 0 : 10) + (int) days;
            if (score < bestScore) {
                best = i;
                bestScore = score;
            }
        }
        return best;
    }

    private static boolean writes(JobType type, String entryKind) {
        Optional<String> kind = logKind(entryKind);
        return switch (type) {
            case REVIEW ->
                kind.filter(k -> k.equals("INITIAL") || k.equals("RE_REVIEW")).isPresent();
            case EXPORT, CARRY_FORWARD -> kind.filter("HUMAN_PASS"::equals).isPresent();
            default -> false;
        };
    }

    /** Whether a log entry's abbreviated sha (at least six hex digits, any case) names the full head. */
    static boolean names(String fullHead, String entrySha) {
        String sha = entrySha.strip().toLowerCase(Locale.ROOT);
        return sha.length() >= 6
                && sha.matches("[0-9a-f]+")
                && fullHead.toLowerCase(Locale.ROOT).startsWith(sha);
    }

    /** When a job ran: its start, or its creation while it waits. */
    static Instant at(Job job) {
        return job.started().orElse(job.created());
    }

    private static LocalDate day(Instant at) {
        return LocalDate.ofInstant(at, ZoneOffset.UTC);
    }

    /** A sha as the contract takes it: 7 to 40 lowercase hex digits. Anything else is left out. */
    static Optional<String> head(String sha) {
        String s = sha.strip().toLowerCase(Locale.ROOT);
        return HEAD.matcher(s).matches() ? Optional.of(s) : Optional.empty();
    }

    /** Findings an entry left open (Open or Regressed), per severity. */
    static Map<String, Integer> openFindings(List<DispositionRow> rows) {
        Map<Severity, Integer> counts = new EnumMap<>(Severity.class);
        for (DispositionRow row : rows) {
            if (row.disposition().keepsFindingOpen()) {
                counts.merge(row.id().letter(), 1, Integer::sum);
            }
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        counts.forEach((severity, n) -> out.put(severity.name(), n));
        return out;
    }

    /** A REVIEW job's {@code params.context}, the user's own text, when it is a string. */
    static Optional<String> context(String params) {
        try {
            JsonNode node = JSON.readTree(params).path("context");
            return node.isString() && !node.asString().isBlank() ? Optional.of(cut(node.asString())) : Optional.empty();
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }

    /**
     * Text cut to {@link #MAX_TEXT} characters, counted as {@code NewJobs} counts a context: in code points, so 2,000
     * emoji are all kept (wave UXa review, UX-3 smaller). Never inside a surrogate pair.
     */
    static String cut(String text) {
        if (text.codePointCount(0, text.length()) <= MAX_TEXT) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, MAX_TEXT));
    }
}
