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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
 * <p>A job wrote an entry when it succeeded, the entry is of its kind (a review writes {@code initial review} or
 * {@code re-review}, an export or a carry forward {@code human pass}) and is dated within a day of the job (the file
 * holds dates only, written in whatever zone the writer ran). A review's entry must also name the job's head. An export
 * writes the reviewed head, not the job's, so for a human pass the head only decides between candidates. Jobs are
 * paired oldest first, each with the oldest entry that fits, so repeated runs pair in order.
 */
public final class ReviewHistory {

    /** The contract's limit on verdict and context text. */
    static final int MAX_TEXT = 2_000;

    /** Job types that are review runs. */
    static final Set<JobType> RUN_TYPES = Set.of(JobType.REVIEW, JobType.EXPORT, JobType.CARRY_FORWARD);

    private static final Pattern HEAD = Pattern.compile("[0-9a-f]{7,40}");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ReviewHistory() {}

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
        List<Job> runs = jobs.stream()
                .filter(j -> RUN_TYPES.contains(j.type()))
                .sorted(Comparator.comparing(Job::created).thenComparing(j -> j.id().value()))
                .toList();
        Map<Job, Integer> pairs = pair(runs, log);
        List<Row> rows = new ArrayList<>();
        for (Job job : runs) {
            Optional<LogEntry> entry = Optional.ofNullable(pairs.get(job)).map(log::get);
            rows.add(new Row(
                    day(at(job)),
                    Optional.of(job),
                    entry,
                    Optional.ofNullable(pairs.get(job)).orElse(-1)));
        }
        for (int i = 0; i < log.size(); i++) {
            if (!pairs.containsValue(i) && logKind(log.get(i).kind()).isPresent()) {
                rows.add(new Row(log.get(i).date(), Optional.empty(), Optional.of(log.get(i)), i));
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
    private record Row(LocalDate day, Optional<Job> job, Optional<LogEntry> entry, int fileOrder) {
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
                    j.headSha().flatMap(ReviewHistory::head),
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

    /**
     * Which entry each succeeded job wrote, as an index into {@code log}. Jobs come oldest first and take the best
     * free entry: one naming their head over one that does not, then the nearest day, then the oldest.
     */
    static Map<Job, Integer> pair(List<Job> runsOldestFirst, List<LogEntry> log) {
        Map<Job, Integer> pairs = new LinkedHashMap<>();
        for (Job job : runsOldestFirst) {
            if (job.status() != JobStatus.SUCCEEDED) {
                continue;
            }
            LocalDate day = day(at(job));
            int best = -1;
            int bestScore = Integer.MAX_VALUE;
            for (int i = log.size() - 1; i >= 0; i--) {
                LogEntry e = log.get(i);
                if (pairs.containsValue(i) || !writes(job.type(), e.kind())) {
                    continue;
                }
                long days = Math.abs(ChronoUnit.DAYS.between(e.date(), day));
                boolean named = job.headSha().map(h -> names(h, e.sha())).orElse(false);
                if (days > 1 || (job.type() == JobType.REVIEW && !named)) {
                    continue;
                }
                int score = (named ? 0 : 10) + (int) days;
                if (score < bestScore) {
                    best = i;
                    bestScore = score;
                }
            }
            if (best >= 0) {
                pairs.put(job, best);
            }
        }
        return pairs;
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

    /** Text cut to {@link #MAX_TEXT} characters, never inside a surrogate pair. */
    static String cut(String text) {
        if (text.length() <= MAX_TEXT) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(MAX_TEXT - 1)) ? MAX_TEXT - 1 : MAX_TEXT;
        return text.substring(0, end);
    }
}
