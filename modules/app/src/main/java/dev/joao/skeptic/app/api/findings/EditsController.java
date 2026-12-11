package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.jobs.JobJson;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.HumanFinding;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.review.ResumableReviews;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Human edits of findings and their export (DESIGN §7.8): {@code PATCH /api/findings/{key}},
 * {@code POST /api/prs/{n}/findings}, {@code POST /api/edits/{id}/undo} and {@code POST /api/prs/{n}/export}. Each
 * edit is a pending edit in the findings module until an EXPORT job writes it. Text the user types is untrusted like
 * everything else and leaves only as JSON strings.
 */
@RestController
public class EditsController {

    /** Who the app records as making an edit: there is one local user. */
    static final String BY = "user";

    /** Jobs that write the review file: one of them queued or running makes an export wait ({@code PR_BUSY}). */
    static final Set<JobType> WRITERS = java.util.Arrays.stream(JobType.values())
            .filter(JobType::writesReviewFile)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    private static final Set<String> ACTIONS = Set.of("severity", "text", "accept", "void");
    private static final List<String> TEXT_FIELDS = List.of("title", "where", "what", "failure", "rule");
    private static final Set<String> NEW_FINDING_FIELDS =
            Set.of("severity", "introduced", "anchor", "title", "where", "what", "failure", "rule");
    private static final Set<String> ANCHOR_FIELDS = Set.of("head", "path", "side", "lines");

    private final PrHeads heads;
    private final FindingQuery findings;
    private final PendingEdits edits;
    private final WorkspaceReviewFiles reviewFiles;
    private final ReviewFileLint lint;
    private final JobQueue queue;
    private final HumanPassGate gate;
    private final ResumableReviews resumable;
    private final FindingExtras extras;

    public EditsController(
            PrHeads heads,
            FindingQuery findings,
            PendingEdits edits,
            WorkspaceReviewFiles reviewFiles,
            ReviewFileLint lint,
            JobQueue queue,
            HumanPassGate gate,
            ResumableReviews resumable,
            FindingExtras extras) {
        this.heads = heads;
        this.findings = findings;
        this.edits = edits;
        this.reviewFiles = reviewFiles;
        this.lint = lint;
        this.queue = queue;
        this.gate = gate;
        this.resumable = resumable;
        this.extras = extras;
    }

    /** A 409 {@code HUMAN_PASS_UNSUPPORTED} while the linter refuses a human pass (W-1). Undo stays open. */
    private void open() {
        open(gate);
    }

    /** A 409 {@code HUMAN_PASS_UNSUPPORTED} while {@code gate} refuses a human pass (W-1). */
    static void open(HumanPassGate gate) {
        Optional<String> refusal = gate.refusal();
        if (refusal.isPresent()) {
            throw WorkspaceProblems.refusal(
                    WorkspaceProblems.HUMAN_PASS_UNSUPPORTED, refusal.get(), List.of(refusal.get()));
        }
    }

    /** One action of the contract's {@code FindingEdit}, stored as a pending edit. */
    @PatchMapping(
            path = "/api/findings/{key}",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public FindingJson edit(@PathVariable("key") String key, @RequestBody JsonNode body) {
        FindingView finding = finding(key);
        open();
        if (!body.isObject()
                || body.size() != 1
                || !ACTIONS.contains(body.propertyNames().iterator().next())) {
            throw ApiProblems.badRequest("Exactly one of severity, text, accept or void");
        }
        String action = body.propertyNames().iterator().next();
        JsonNode value = body.get(action);
        EditOutcome outcome = switch (action) {
            case "severity" -> edits.changeSeverity(finding.key(), severity(value), BY);
            case "text" -> edits.editText(finding.key(), text(value), BY);
            case "accept" -> edits.accept(finding.key(), accepted(value, finding), BY);
            default ->
                edits.voidFinding(finding.key(), required(only(object(value, "void"), Set.of("reason")), "reason"), BY);
        };
        recorded(outcome);
        return json(finding.key());
    }

    /** A finding the user adds at lines of a synced head: a pending add until export. */
    @PostMapping(
            path = "/api/prs/{n}/findings",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<FindingJson> add(@PathVariable("n") String n, @RequestBody JsonNode body) {
        PrNumber pr = heads.pr(n);
        open();
        if (!body.isObject()) {
            throw ApiProblems.badRequest("A finding is an object");
        }
        only(body, NEW_FINDING_FIELDS);
        JsonNode anchor = only(object(body.get("anchor"), "anchor"), ANCHOR_FIELDS);
        PrSnapshot snapshot = heads.snapshot(n, optional(anchor, "head"));
        Side side = enumValue(Side.class, required(anchor, "side"), "side");
        CommitSha commit = side == Side.HEAD ? snapshot.head() : snapshot.mergeBase();
        HumanFinding finding = new HumanFinding(
                severity(body.get("severity")),
                enumValue(Introduced.class, optional(body, "introduced").orElse("INTRODUCED"), "introduced"),
                findingText(body, Optional.empty()),
                new HumanFinding.Location(
                        commit, PrHeads.repoPath(required(anchor, "path")), side, lines(anchor.get("lines"))));
        PendingEdit edit = recorded(edits.add(pr, finding, BY));
        return ResponseEntity.status(HttpStatus.CREATED).body(json(edit.finding()));
    }

    /** Undoes a pending edit. Undoing an add removes the finding. */
    @PostMapping(path = "/api/edits/{id}/undo", produces = MediaType.APPLICATION_JSON_VALUE)
    public FindingJson.PendingEditJson undo(@PathVariable("id") String id) {
        EditId edit;
        try {
            edit = EditId.of(id);
        } catch (IllegalArgumentException e) {
            throw ApiProblems.notFound("No edit " + id);
        }
        return FindingJson.PendingEditJson.undone(recorded(edits.undo(edit, BY)), extras.reopenAs());
    }

    /**
     * Checks that an export can run and enqueues it. The checks are the ones the export makes, so a refusal comes
     * back at once with its code: the job's own result can still differ if the file changes in between.
     */
    @PostMapping(path = "/api/prs/{n}/export", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JobJson> export(@PathVariable("n") String n) {
        PrSnapshot snapshot = heads.snapshot(n, Optional.empty());
        PrNumber pr = snapshot.pr();
        open();
        if (busy(queue.list(JobFilter.forPr(pr.value())))) {
            throw WorkspaceProblems.refusal(
                    WorkspaceProblems.PR_BUSY,
                    "An export or a review of PR " + pr.value() + " is queued or running",
                    List.of());
        }
        Optional<ResumableReviews.Resumable> resumable = this.resumable.of(pr);
        if (resumable.isPresent()) {
            // The export job refuses with the same check and code (W-3). The job is a field, so the UI dismisses
            // the one the refusal is about (F17-2)
            ErrorResponseException refusal = WorkspaceProblems.refusal(
                    ResumableReviews.CODE,
                    "A review of PR " + pr.value() + " can still be resumed, so it can't be exported now",
                    List.of(resumable.get().reason()));
            refusal.getBody()
                    .setProperty(WorkspaceProblems.JOB, resumable.get().job().value());
            throw refusal;
        }
        List<PendingEdit> pending = edits.pending(pr);
        if (pending.isEmpty()) {
            throw WorkspaceProblems.refusal(
                    WorkspaceProblems.NOTHING_PENDING, "PR " + pr.value() + " has no pending edits", List.of());
        }
        reopensNeedNewIds(pending);
        Optional<WorkspaceReviewFiles.Read> found;
        try {
            found = reviewFiles.find(pr);
        } catch (ErrorResponseException e) {
            // Several review files, a link or an oversized file
            throw refused(
                    List.of(Optional.ofNullable(e.getBody().getDetail()).orElse("The review file can't be read")));
        }
        WorkspaceReviewFiles.Read file =
                found.orElseThrow(() -> refused(List.of("PR " + pr.value() + " has no review file")));
        ReviewFileLint.Result verdict = lint.lint(pr, file.path(), file.bytes());
        switch (verdict.status()) {
            case FAILED ->
                throw WorkspaceProblems.refusal(
                        WorkspaceProblems.LINT_FAILED,
                        "The review file fails the linter, so it is read-only until a review job fixes it",
                        verdict.errors());
            case UNAVAILABLE -> throw refused(verdict.errors());
            case PASSED -> {
                // Ready
            }
        }
        Job job = queue.enqueue(new EnqueueRequest(
                JobType.EXPORT, OptionalInt.of(pr.value()), snapshot.head().hex(), "{}", JobPriority.USER));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(JobJson.of(job));
    }

    /**
     * A 409 {@code REOPEN_NEEDS_NEW_ID} when a pending reopen cannot be exported under its own id: the user's linter
     * takes no closed id back (THR §3.3). The export would refuse it and write nothing, so the user is told now, each
     * finding named with the way out: undo the reopen and add the finding again, its What led by "Reopens &lt;id&gt;.".
     */
    private void reopensNeedNewIds(List<PendingEdit> pending) {
        List<PendingEdit> reopens =
                pending.stream().filter(e -> e.kind() == EditKind.REOPEN).toList();
        if (reopens.isEmpty() || extras.reopenAs() == FindingJson.ReopenAs.SAME_ID) {
            return;
        }
        List<String> errors = reopens.stream().map(this::readd).toList();
        throw WorkspaceProblems.refusal(
                EditOutcome.REOPEN_NEEDS_NEW_ID,
                "The linter does not accept a closed finding's id coming back: undo the reopen and add the finding again",
                errors);
    }

    /** One reopen that needs a new id, and the finding to add in its place. */
    private String readd(PendingEdit reopen) {
        String id = findings.finding(reopen.finding())
                .flatMap(FindingView::fileId)
                .map(Object::toString)
                .orElse(reopen.finding().value());
        return edits.reopenAsNew(reopen.finding())
                .map(add -> id + ": undo the reopen (edit " + reopen.id().value() + ") and add it again as \""
                        + add.text().title() + "\", its What starting \""
                        + whatStart(add.text().what()) + "\"")
                .orElse(id + ": undo the reopen (edit " + reopen.id().value()
                        + ") and add the finding again with \"Reopens " + id + ".\" leading its What");
    }

    /** The first words of a What, enough to show it leads with "Reopens". */
    private static String whatStart(String what) {
        int end = what.offsetByCodePoints(0, Math.min(what.codePointCount(0, what.length()), 80));
        return what.substring(0, end) + (end < what.length() ? "..." : "");
    }

    /** Whether a job that writes the review file is queued or running. */
    static boolean busy(List<Job> jobs) {
        return jobs.stream()
                .anyMatch(j -> WRITERS.contains(j.type()) && !j.status().isTerminal());
    }

    private static ErrorResponseException refused(List<String> reasons) {
        return WorkspaceProblems.refusal(WorkspaceProblems.EXPORT_REFUSED, "The export can't be built", reasons);
    }

    /** The finding as the workspace lists it, with its edits, proposals and thread size. */
    private FindingJson json(FindingKey key) {
        FindingView view = findings.finding(key).orElseThrow(() -> ApiProblems.notFound("No finding " + key));
        Map<String, String> bodies = reviewFiles.bodies(view.pr());
        return FindingJson.of(view, bodies, extras.of(key));
    }

    private FindingView finding(String key) {
        FindingKey findingKey;
        try {
            findingKey = FindingKey.of(key);
        } catch (IllegalArgumentException e) {
            throw ApiProblems.notFound("No finding " + key);
        }
        return findings.finding(findingKey).orElseThrow(() -> ApiProblems.notFound("No finding " + key));
    }

    /** The recorded edit, or the refusal as 404, 400 or 409 with its reasons. */
    static PendingEdit recorded(EditOutcome outcome) {
        return switch (outcome) {
            case EditOutcome.Recorded recorded -> recorded.edit();
            case EditOutcome.Refused refused -> {
                HttpStatus status = switch (refused.refusal()) {
                    case NOT_FOUND -> HttpStatus.NOT_FOUND;
                    case INVALID -> HttpStatus.BAD_REQUEST;
                    case CONFLICT -> HttpStatus.CONFLICT;
                };
                ErrorResponseException problem =
                        WorkspaceProblems.withErrors(status, String.join("; ", refused.reasons()), refused.reasons());
                // The code the client acts on, such as PROPOSAL_STALE or REOPEN_NEEDS_NEW_ID (THR-2)
                refused.code().ifPresent(code -> problem.getBody().setProperty(ApiProblems.CODE, code));
                throw problem;
            }
        };
    }

    private static EditPayload.Text text(JsonNode value) {
        JsonNode text = only(object(value, "text"), Set.copyOf(TEXT_FIELDS));
        EditPayload.Text fields;
        try {
            fields = new EditPayload.Text(
                    optional(text, "title"),
                    optional(text, "where"),
                    optional(text, "what"),
                    optional(text, "failure"),
                    optional(text, "rule"));
        } catch (IllegalArgumentException e) {
            throw ApiProblems.badRequest("A text edit changes at least one of title, where, what, failure or rule");
        }
        return fields;
    }

    private static FindingText accepted(JsonNode value, FindingView draft) {
        if (value.isBoolean()) {
            throw WorkspaceProblems.withErrors(
                    HttpStatus.BAD_REQUEST,
                    "Accepting a draft needs its where, what, failure and rule",
                    List.of("accept must carry where, what, rule and, unless the finding is a NIT, failure"));
        }
        return findingText(only(object(value, "accept"), Set.copyOf(TEXT_FIELDS)), Optional.of(draft.title()));
    }

    /** The skill's fields: {@code where}, {@code what} and {@code rule} required, {@code title} too unless given. */
    private static FindingText findingText(JsonNode node, Optional<String> defaultTitle) {
        List<String> missing = new ArrayList<>();
        Optional<String> title = optional(node, "title").or(() -> defaultTitle);
        for (String field : TEXT_FIELDS) {
            if (field.equals("failure") || (field.equals("title") && title.isPresent())) {
                continue;
            }
            if (optional(node, field).isEmpty()) {
                missing.add(field + " is required");
            }
        }
        if (!missing.isEmpty()) {
            throw WorkspaceProblems.withErrors(HttpStatus.BAD_REQUEST, String.join("; ", missing), missing);
        }
        return new FindingText(
                title.orElseThrow(),
                optional(node, "where").orElseThrow(),
                optional(node, "what").orElseThrow(),
                optional(node, "failure"),
                optional(node, "rule").orElseThrow());
    }

    private static Severity severity(JsonNode value) {
        if (value == null || !value.isString()) {
            throw ApiProblems.badRequest("severity must be BLOCKER, WARNING, SUGGESTION or NIT");
        }
        return enumValue(Severity.class, value.asString(), "severity");
    }

    private static LineRange lines(JsonNode value) {
        JsonNode lines = object(value, "lines");
        JsonNode start = lines.get("start");
        JsonNode end = lines.get("end");
        if (start == null || end == null || !start.isInt() || !end.isInt()) {
            throw ApiProblems.badRequest("lines needs whole numbers start and end");
        }
        try {
            return LineRange.of(start.asInt(), end.asInt());
        } catch (IllegalArgumentException e) {
            throw ApiProblems.badRequest("lines start at 1 and end at or after start");
        }
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String value, String name) {
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            throw ApiProblems.badRequest("Unknown " + name + " " + value);
        }
    }

    private static JsonNode object(JsonNode value, String name) {
        if (value == null || !value.isObject()) {
            throw ApiProblems.badRequest(name + " must be an object");
        }
        return value;
    }

    /**
     * The object, when it has no field but {@code allowed}. Anything else is a 400 naming the fields, so a client
     * that still sends {@code body} (the free text the skill's fields replaced, A-1) is told, not silently dropped.
     */
    private static JsonNode only(JsonNode node, Set<String> allowed) {
        List<String> unknown = node.propertyNames().stream()
                .filter(name -> !allowed.contains(name))
                .sorted()
                .map(name -> "unknown field " + name)
                .toList();
        if (!unknown.isEmpty()) {
            throw WorkspaceProblems.withErrors(HttpStatus.BAD_REQUEST, String.join("; ", unknown), unknown);
        }
        return node;
    }

    private static String required(JsonNode node, String name) {
        return optional(node, name).orElseThrow(() -> ApiProblems.badRequest(name + " is required"));
    }

    /** A string field, empty when absent or null. Any other type is a 400. */
    private static Optional<String> optional(JsonNode node, String name) {
        JsonNode value = node.get(name);
        if (value == null || value.isNull()) {
            return Optional.empty();
        }
        if (!value.isString()) {
            throw ApiProblems.badRequest(name + " must be a string");
        }
        return Optional.of(value.asString());
    }
}
