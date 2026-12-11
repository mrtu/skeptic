package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.app.api.findings.HistoryJson.ActivityItemJson;
import dev.joao.skeptic.app.api.findings.HistoryJson.ActivityJson;
import dev.joao.skeptic.app.api.findings.HistoryJson.AppliedJson;
import dev.joao.skeptic.app.api.findings.HistoryJson.EventJson;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.app.api.prs.ReviewHistory;
import dev.joao.skeptic.app.api.prs.ReviewHistory.ReviewRunJson;
import dev.joao.skeptic.app.api.prs.ReviewStatuses;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.events.FindingEvents;
import dev.joao.skeptic.findings.rollback.RollbackOutcome;
import dev.joao.skeptic.findings.rollback.RollbackPlan;
import dev.joao.skeptic.findings.rollback.Rollbacks;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * A finding's history and its rollback, and a PR's activity (THR §4.3, §5.1, §6): {@code GET
 * /api/findings/{key}/events}, {@code GET /api/prs/{n}/activity} and {@code POST /api/findings/{key}/rollback}.
 * History is append-only: nothing here rewrites an event, and a rollback adds pending edits the user exports like any
 * other, with one {@code ROLLBACK_REQUESTED} event.
 */
@RestController
public class HistoryController {

    /** The problem code of a rollback whose plan moved since the preview. */
    public static final String ROLLBACK_PLAN_CHANGED = Rollbacks.ROLLBACK_PLAN_CHANGED;

    /** How many events one read of the store takes while a page of activity fills. */
    static final int EVENT_BATCH = FindingEvents.MAX_LIMIT;

    private final FindingQuery findings;
    private final FindingEvents events;
    private final Rollbacks rollbacks;
    private final PrHeads heads;
    private final ReviewStatuses statuses;
    private final JobQueue queue;
    private final HumanPassGate gate;
    private final FindingExtras extras;
    private final PendingEdits edits;

    public HistoryController(
            FindingQuery findings,
            FindingEvents events,
            Rollbacks rollbacks,
            PrHeads heads,
            ReviewStatuses statuses,
            JobQueue queue,
            HumanPassGate gate,
            FindingExtras extras,
            PendingEdits edits) {
        this.findings = findings;
        this.events = events;
        this.rollbacks = rollbacks;
        this.heads = heads;
        this.statuses = statuses;
        this.queue = queue;
        this.gate = gate;
        this.extras = extras;
        this.edits = edits;
    }

    /** The finding's events, newest first, paged by event id. A discarded draft's history stays readable. */
    @GetMapping(path = "/api/findings/{key}/events", produces = MediaType.APPLICATION_JSON_VALUE)
    public List<EventJson> events(
            @PathVariable("key") String key,
            @RequestParam(name = "before", required = false) Optional<String> before,
            @RequestParam(name = "limit", defaultValue = "50") int limit) {
        FindingKey finding = ThreadsController.key(key);
        if (limit < 1 || limit > FindingEvents.MAX_LIMIT) {
            throw ApiProblems.badRequest("limit must be between 1 and " + FindingEvents.MAX_LIMIT);
        }
        before.filter(b -> !Ulid.isValid(b)).ifPresent(b -> {
            throw ApiProblems.badRequest("before must be an event id");
        });
        List<FindingEvent> page = events.of(finding, before, limit);
        if (page.isEmpty()
                && findings.finding(finding).isEmpty()
                && events.of(finding, Optional.empty(), 1).isEmpty()) {
            throw ApiProblems.notFound("No finding " + key);
        }
        HistoryJson.Edits named = new HistoryJson.Edits(
                edits.pending(finding), edits.closed(finding), edits.proposals(finding), extras.reopenAs());
        return page.stream().map(e -> HistoryJson.event(e, named)).toList();
    }

    /**
     * Every finding's events and the PR's review runs on one time line, newest first. With {@code actor} or {@code
     * operation} only the events they keep, and no runs.
     */
    @GetMapping(path = "/api/prs/{n}/activity", produces = MediaType.APPLICATION_JSON_VALUE)
    public ActivityJson activity(
            @PathVariable("n") String n,
            @RequestParam(name = "before", required = false) Optional<String> before,
            @RequestParam(name = "limit", defaultValue = "100") int limit,
            @RequestParam(name = "actor", required = false) Optional<List<String>> actor,
            @RequestParam(name = "operation", required = false) Optional<List<String>> operation) {
        PrNumber pr = heads.pr(n);
        if (limit < 1 || limit > FindingEvents.MAX_LIMIT) {
            throw ApiProblems.badRequest("limit must be between 1 and " + FindingEvents.MAX_LIMIT);
        }
        if (before.isPresent() && before.get().length() > 200) {
            throw ApiProblems.badRequest("before must be the next of an earlier page");
        }
        Optional<ActivityCursor> cursor = before.map(ActivityCursor::parse);
        Set<Actor.Kind> actors = values(actor, Actor.Kind.class, "actor");
        Set<EventOperation> operations = values(operation, EventOperation.class, "operation");
        FindingEvents.Filter filter = new FindingEvents.Filter(actors, operations);
        boolean withRuns = actors.isEmpty() && operations.isEmpty();

        List<Item> items = new ArrayList<>();
        // Events: the ones after the cursor, a page and one more, so the page knows whether another follows
        Optional<String> eventsBefore = cursor.flatMap(ActivityCursor::eventsBefore);
        int wanted = limit + 1;
        int taken = 0;
        while (taken < wanted) {
            List<FindingEvent> batch = events.ofPr(pr, eventsBefore, EVENT_BATCH, filter);
            for (FindingEvent e : batch) {
                if (taken == wanted) {
                    break;
                }
                long millis = Ulid.timestamp(e.id()).toEpochMilli();
                if (cursor.isEmpty() || cursor.get().before(millis, false, e.id())) {
                    items.add(new Item(millis, false, e.id(), e.at(), Optional.of(e), Optional.empty()));
                    taken++;
                }
            }
            if (batch.size() < EVENT_BATCH) {
                break;
            }
            eventsBefore = Optional.of(batch.getLast().id());
        }
        if (withRuns) {
            List<ReviewRunJson> runs = runs(pr);
            List<String> keys = runKeys(runs);
            for (int i = 0; i < runs.size(); i++) {
                ReviewRunJson run = runs.get(i);
                Instant at = at(run);
                long millis = at.toEpochMilli();
                String id = keys.get(i);
                if (cursor.isEmpty() || cursor.get().before(millis, true, id)) {
                    items.add(new Item(millis, true, id, at, Optional.empty(), Optional.of(run)));
                }
            }
        }
        items.sort(ORDER);
        boolean more = items.size() > limit;
        List<Item> page = items.subList(0, Math.min(limit, items.size()));
        HistoryJson.Edits named =
                new HistoryJson.Edits(edits.pending(pr), edits.closed(pr), edits.proposals(pr), extras.reopenAs());
        Optional<String> next = more
                ? Optional.of(new ActivityCursor(
                                page.getLast().millis(),
                                page.getLast().run(),
                                page.getLast().id())
                        .format())
                : Optional.empty();
        return new ActivityJson(
                page.stream()
                        .map(i -> new ActivityItemJson(
                                i.run() ? "REVIEW_RUN" : "EVENT",
                                i.at(),
                                i.event().map(e -> HistoryJson.event(e, named)),
                                i.review()))
                        .toList(),
                next);
    }

    /** One item of the time line, with the keys it is ordered by. */
    private record Item(
            long millis,
            boolean run,
            String id,
            Instant at,
            Optional<FindingEvent> event,
            Optional<ReviewRunJson> review) {}

    /** Newest first: by time, at one millisecond a run before the events, then by id. */
    private static final Comparator<Item> ORDER = Comparator.comparingLong(Item::millis)
            .thenComparing(Item::run, Comparator.comparing(r -> r ? 1 : 0))
            .thenComparing(Item::id)
            .reversed();

    /** The PR's review runs, from its jobs and its review file's log. A log that can't be read leaves the jobs. */
    private List<ReviewRunJson> runs(PrNumber pr) {
        List<Job> jobs = queue.list(JobFilter.forPr(pr.value()));
        try {
            return statuses.history(pr, jobs);
        } catch (ErrorResponseException e) {
            return ReviewHistory.rows(jobs, List.of());
        }
    }

    /** When a run happened: a job's time, or the start of a log entry's day. */
    static Instant at(ReviewRunJson run) {
        try {
            return Instant.parse(run.date());
        } catch (DateTimeParseException notAnInstant) {
            try {
                return LocalDate.parse(run.date()).atStartOfDay(ZoneOffset.UTC).toInstant();
            } catch (DateTimeParseException notADate) {
                return Instant.EPOCH;
            }
        }
    }

    /**
     * Each run's key in the order: its job, else a hash of its log entry with the entry's ordinal among the log-only
     * runs of the same kind, day and head, counted oldest first (wave THR review, T5-3). Two human passes on one day at
     * one head get two keys, so a page boundary between them skips neither, and a newer entry leaves older keys as
     * they were.
     *
     * @param runs newest first, as the review history lists them
     */
    static List<String> runKeys(List<ReviewRunJson> runs) {
        Map<String, Integer> seen = new HashMap<>();
        String[] keys = new String[runs.size()];
        for (int i = runs.size() - 1; i >= 0; i--) {
            ReviewRunJson run = runs.get(i);
            if (run.job().isPresent()) {
                keys[i] = run.job().get();
            } else {
                String entry = run.kind() + "|" + run.date() + "|" + run.head().orElse("");
                int ordinal = seen.merge(entry, 1, Integer::sum) - 1;
                keys[i] = logKey(entry + "|" + ordinal);
            }
        }
        return List.of(keys);
    }

    private static String logKey(String entry) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(entry.getBytes(StandardCharsets.UTF_8));
            return "log-" + HexFormat.of().formatHex(hash, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static <E extends Enum<E>> Set<E> values(Optional<List<String>> given, Class<E> type, String name) {
        Set<E> out = EnumSet.noneOf(type);
        for (String value : given.orElse(List.of())) {
            for (String one : value.split(",", -1)) {
                try {
                    out.add(Enum.valueOf(type, one.strip()));
                } catch (IllegalArgumentException e) {
                    throw ApiProblems.badRequest("Unknown " + name);
                }
            }
        }
        return out;
    }

    /**
     * {@code {to, preview: true}} answers the plan and changes nothing. {@code {to, planSha256}} creates its edits,
     * origin {@code ROLLBACK} and pending, or answers 409 {@code ROLLBACK_PLAN_CHANGED} with the new plan.
     */
    @PostMapping(
            path = "/api/findings/{key}/rollback",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> rollback(@PathVariable("key") String key, @RequestBody JsonNode body) {
        FindingKey finding = ThreadsController.key(key);
        if (!body.isObject()) {
            throw ApiProblems.badRequest("A rollback is {to, preview} or {to, planSha256}");
        }
        List<String> unknown = body.propertyNames().stream()
                .filter(name -> !Set.of("to", "preview", "planSha256").contains(name))
                .sorted()
                .map(name -> "unknown field " + name)
                .toList();
        if (!unknown.isEmpty()) {
            throw WorkspaceProblems.withErrors(HttpStatus.BAD_REQUEST, String.join("; ", unknown), unknown);
        }
        JsonNode to = body.get("to");
        if (to == null || !to.isString() || !Ulid.isValid(to.asString())) {
            throw ApiProblems.badRequest("to must be the id of an event of this finding");
        }
        JsonNode preview = body.get("preview");
        JsonNode sha = body.get("planSha256");
        if (preview != null && !preview.isBoolean()) {
            throw ApiProblems.badRequest("preview must be true or false");
        }
        boolean previewing = preview != null && preview.asBoolean();
        if (previewing == (sha != null)) {
            throw ApiProblems.badRequest("Give preview: true to plan, or planSha256 to apply the plan previewed");
        }
        if (findings.finding(finding).isEmpty()) {
            throw ApiProblems.notFound("No finding " + key);
        }
        String event = to.asString();
        RollbackPlan plan = rollbacks
                .plan(finding, event)
                .orElseThrow(() -> ApiProblems.badRequest("to is not an event of this finding that changed state"));
        if (previewing) {
            return ResponseEntity.ok(HistoryJson.plan(plan, extras.reopenAs()));
        }
        if (!sha.isString() || !sha.asString().matches("[0-9a-f]{64}")) {
            throw ApiProblems.badRequest("planSha256 must be the plan's SHA-256 in lower-case hex");
        }
        EditsController.open(gate);
        RollbackOutcome outcome = rollbacks.apply(finding, event, sha.asString(), EditsController.BY);
        return switch (outcome) {
            case RollbackOutcome.Applied applied -> {
                if (applied.event().isEmpty()) {
                    throw ApiProblems.badRequest("Nothing to revert: the finding is already as that event left it");
                }
                yield ResponseEntity.status(HttpStatus.CREATED)
                        .body(new AppliedJson(
                                applied.event().get(),
                                applied.created().stream()
                                        .map(e -> FindingJson.PendingEditJson.of(e, extras.reopenAs()))
                                        .toList()));
            }
            case RollbackOutcome.Refused refused -> throw refused(finding, event, refused);
        };
    }

    private ErrorResponseException refused(FindingKey finding, String event, RollbackOutcome.Refused refused) {
        if (refused.code().filter(ROLLBACK_PLAN_CHANGED::equals).isPresent()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                    HttpStatus.CONFLICT, "The finding changed since the preview: here is the new plan");
            problem.setProperty(ApiProblems.CODE, ROLLBACK_PLAN_CHANGED);
            problem.setProperty(WorkspaceProblems.ERRORS, refused.reasons());
            rollbacks
                    .plan(finding, event)
                    .ifPresent(p -> problem.setProperty("plan", HistoryJson.plan(p, extras.reopenAs())));
            return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
        }
        HttpStatus status = switch (refused.refusal()) {
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case INVALID -> HttpStatus.BAD_REQUEST;
            case CONFLICT -> HttpStatus.CONFLICT;
        };
        ErrorResponseException problem =
                WorkspaceProblems.withErrors(status, String.join("; ", refused.reasons()), refused.reasons());
        refused.code().ifPresent(code -> problem.getBody().setProperty(ApiProblems.CODE, code));
        return problem;
    }
}
