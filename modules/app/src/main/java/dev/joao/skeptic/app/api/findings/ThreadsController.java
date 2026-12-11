package dev.joao.skeptic.app.api.findings;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.app.api.findings.FindingJson.PendingEditJson;
import dev.joao.skeptic.app.api.findings.FindingJson.ReopenAs;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.jobs.JobJson;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.edits.Proposal;
import dev.joao.skeptic.findings.thread.Author;
import dev.joao.skeptic.findings.thread.PostOutcome;
import dev.joao.skeptic.findings.thread.ThreadMessage;
import dev.joao.skeptic.findings.thread.Threads;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.ask.AskRuns;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * A finding's conversation with the agent (THR §1, §2, §6): {@code GET /api/findings/{key}/thread} and {@code POST
 * /api/findings/{key}/thread/messages}. Stored by Skeptic only, never posted to GitHub, never written into the review
 * file. Every message and proposal is untrusted text and leaves only as JSON strings, byte for byte as stored, for the
 * UI's safe renderer.
 *
 * <p>A reply costs money, so the agent runs only when the user's own POST says {@code ask: true}, never by itself: the
 * message is posted and the {@code ASK} job enqueued at once by {@link AskRequests}, which refuses before anything is
 * posted.
 */
@RestController
public class ThreadsController {

    private static final Set<String> FIELDS = Set.of("text", "context", "ask");

    private final FindingQuery findings;
    private final Threads threads;
    private final PendingEdits edits;
    private final AskRequests asks;
    private final AskRuns runs;
    private final JobQueue queue;
    private final FindingExtras extras;

    public ThreadsController(
            FindingQuery findings,
            Threads threads,
            PendingEdits edits,
            AskRequests asks,
            AskRuns runs,
            JobQueue queue,
            FindingExtras extras) {
        this.findings = findings;
        this.threads = threads;
        this.edits = edits;
        this.asks = asks;
        this.runs = runs;
        this.queue = queue;
        this.extras = extras;
    }

    /**
     * The contract's {@code Thread}.
     *
     * @param running the {@code ASK} job queued or running for the finding
     * @param remainingUsd what remains under the cap of the PR's latest synced head
     * @param readOnly no user message is taken: 200 messages, or the finding is gone
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record ThreadJson(
            String finding,
            List<MessageJson> messages,
            List<PendingEditJson> proposals,
            Optional<JobJson> running,
            BigDecimal remainingUsd,
            boolean readOnly) {}

    /**
     * The contract's {@code ThreadMessage}. Text and context are untrusted for every author, served as stored.
     *
     * @param proposals the edits the agent proposed with this reply, or that hang from the system message of an ask
     *     that ended without one
     * @param costUsd what the reply cost, for an agent or system message of an ask that ran
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record MessageJson(
            String id,
            String finding,
            Author.Kind author,
            Optional<String> by,
            String text,
            Optional<String> context,
            Optional<String> job,
            Optional<String> head,
            Optional<String> replyTo,
            Optional<List<String>> proposals,
            Optional<BigDecimal> costUsd,
            Instant createdAt) {}

    /** The answer to a post: the message, and the reply's job when one was enqueued. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record PostedJson(MessageJson message, Optional<JobJson> job) {}

    @GetMapping(path = "/api/findings/{key}/thread", produces = MediaType.APPLICATION_JSON_VALUE)
    public ThreadJson thread(@PathVariable("key") String key) {
        FindingKey finding = key(key);
        List<ThreadMessage> messages = threads.of(finding);
        Optional<FindingView> view = findings.finding(finding);
        // A discarded draft's thread stays readable, from its messages' PR
        PrNumber pr = view.map(FindingView::pr)
                .or(() -> messages.stream().findFirst().map(ThreadMessage::pr))
                .orElseThrow(() -> ApiProblems.notFound("No finding " + key));
        Map<String, List<String>> proposed = proposedBy(finding);
        ReopenAs as = extras.reopenAs();
        return new ThreadJson(
                finding.value(),
                messages.stream().map(m -> json(m, proposed)).toList(),
                view.isEmpty()
                        ? List.of()
                        : edits.proposals(finding).stream()
                                .map(p -> PendingEditJson.of(p, as))
                                .toList(),
                running(pr, finding).map(JobJson::of),
                asks.remainingUsd(pr),
                threads.readOnly(finding));
    }

    /**
     * Posts the user's message. With {@code ask: true} (Send) the agent's reply is enqueued at once, its limits checked
     * before anything is posted. With {@code ask: false} (Note) it is posted only.
     */
    @PostMapping(
            path = "/api/findings/{key}/thread/messages",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PostedJson> post(@PathVariable("key") String key, @RequestBody JsonNode body) {
        FindingKey finding = key(key);
        NewMessage message = newMessage(body);
        FindingView view = findings.finding(finding).orElseThrow(() -> ApiProblems.notFound("No finding " + key));
        PrNumber pr = view.pr();
        if (threads.readOnly(finding)) {
            throw WorkspaceProblems.refusal(
                    "THREAD_FULL",
                    "The thread has " + threads.size(finding) + " messages and is read-only",
                    List.of("the thread has " + threads.size(finding) + " messages, the most is " + Threads.MAX_MESSAGES
                            + " with room for an answer"));
        }
        if (!message.ask()) {
            ThreadMessage posted = post(finding, message, asks.head(pr));
            return ResponseEntity.status(HttpStatus.ACCEPTED)
                    .body(new PostedJson(json(posted, Map.of()), Optional.empty()));
        }
        Holder posted = new Holder();
        AskRequests.Asked asked = asks.ask(pr, finding, () -> {
            posted.message = post(finding, message, asks.head(pr));
            return posted.message.id();
        });
        ThreadMessage sent = posted.message;
        if (sent == null) {
            throw new IllegalStateException("the message was not posted");
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(new PostedJson(json(sent, Map.of()), Optional.of(JobJson.of(asked.job()))));
    }

    /** The message the post wrote, for the answer. */
    private static final class Holder {
        @org.jspecify.annotations.Nullable
        ThreadMessage message;
    }

    /** The contract's {@code NewThreadMessage}. */
    private record NewMessage(String text, Optional<String> context, boolean ask) {}

    private static NewMessage newMessage(JsonNode body) {
        if (!body.isObject()) {
            throw ApiProblems.badRequest("A message is an object with text and ask");
        }
        List<String> unknown = body.propertyNames().stream()
                .filter(name -> !FIELDS.contains(name))
                .sorted()
                .map(name -> "unknown field " + name)
                .toList();
        if (!unknown.isEmpty()) {
            throw WorkspaceProblems.withErrors(HttpStatus.BAD_REQUEST, String.join("; ", unknown), unknown);
        }
        JsonNode text = body.get("text");
        if (text == null || !text.isString()) {
            throw ApiProblems.badRequest("text is required, a string");
        }
        JsonNode ask = body.get("ask");
        if (ask == null || !ask.isBoolean()) {
            throw ApiProblems.badRequest("ask is required, true to ask the agent or false to post a note");
        }
        JsonNode context = body.get("context");
        if (context != null && !context.isNull() && !context.isString()) {
            throw ApiProblems.badRequest("context must be a string");
        }
        NewMessage message = new NewMessage(
                text.asString(),
                context == null || context.isNull() ? Optional.empty() : Optional.of(context.asString()),
                ask.asBoolean());
        // The limits the thread keeps, checked before a reply is enqueued: the thread checks them again on the text it
        // stores, its control characters removed
        List<String> problems = new ArrayList<>();
        String stripped = message.text().strip();
        if (stripped.isEmpty()) {
            problems.add("the message is blank");
        } else if (stripped.codePointCount(0, stripped.length()) > Threads.MAX_TEXT) {
            problems.add("the message has more than " + Threads.MAX_TEXT + " characters");
        }
        message.context()
                .filter(c -> c.codePointCount(0, c.length()) > Threads.MAX_CONTEXT)
                .ifPresent(c -> problems.add("the context has more than " + Threads.MAX_CONTEXT + " characters"));
        if (!problems.isEmpty()) {
            throw WorkspaceProblems.withErrors(HttpStatus.BAD_REQUEST, String.join("; ", problems), problems);
        }
        return message;
    }

    /** Posts the user's message at the PR's latest synced head, or answers the thread's refusal. */
    private ThreadMessage post(FindingKey finding, NewMessage message, Optional<CommitSha> head) {
        if (head.isEmpty()) {
            throw ApiProblems.conflict("The finding's PR has not been synced, so a message has no head to be about");
        }
        PostOutcome outcome = threads.post(
                finding,
                Author.user(EditsController.BY),
                message.text(),
                message.context(),
                Optional.empty(),
                head,
                Optional.empty());
        return switch (outcome) {
            case PostOutcome.Posted posted -> posted.message();
            case PostOutcome.Refused refused -> {
                String detail = String.join("; ", refused.reasons());
                throw switch (refused.refusal()) {
                    case NOT_FOUND -> ApiProblems.notFound(detail);
                    case INVALID -> WorkspaceProblems.withErrors(HttpStatus.BAD_REQUEST, detail, refused.reasons());
                    case THREAD_FULL -> WorkspaceProblems.refusal("THREAD_FULL", detail, refused.reasons());
                };
            }
        };
    }

    /** The {@code ASK} job queued or running for the finding, if any. */
    private Optional<Job> running(PrNumber pr, FindingKey finding) {
        return queue.list(JobFilter.forPr(pr.value())).stream()
                .filter(j -> j.type() == JobType.ASK && !j.status().isTerminal())
                .filter(j -> AskRequests.finding(j).filter(finding::equals).isPresent())
                .findFirst();
    }

    /** The ids of the edits the agent proposed, by the message they hang from, in the order they were made. */
    private Map<String, List<String>> proposedBy(FindingKey finding) {
        Map<String, List<String>> out = new HashMap<>();
        Map<String, PendingEdit> all = new LinkedHashMap<>();
        Stream.of(
                        edits.pending(finding).stream(),
                        edits.proposals(finding).stream().map(Proposal::edit),
                        edits.closed(finding).stream().map(c -> c.edit()))
                .flatMap(s -> s)
                .forEach(e -> all.putIfAbsent(e.id().value(), e));
        all.values().stream()
                .sorted(java.util.Comparator.comparing(e -> e.id().value()))
                .forEach(e -> e.proposal()
                        .flatMap(PendingEdit.Proposed::message)
                        .ifPresent(m ->
                                out.computeIfAbsent(m, k -> new ArrayList<>()).add(e.id().value())));
        return out;
    }

    private MessageJson json(ThreadMessage m, Map<String, List<String>> proposed) {
        Optional<BigDecimal> cost = m.author().kind() == Author.Kind.USER
                ? Optional.empty()
                : m.job()
                        .flatMap(runs::find)
                        .map(r -> BigDecimal.valueOf(r.costUsd())
                                .setScale(6, RoundingMode.HALF_UP)
                                .stripTrailingZeros());
        return new MessageJson(
                m.id(),
                m.finding().value(),
                m.author().kind(),
                m.author().by(),
                m.text(),
                m.context(),
                m.job().map(JobId::value),
                m.head().map(CommitSha::hex),
                m.replyTo(),
                Optional.ofNullable(proposed.get(m.id())).map(List::copyOf),
                cost,
                m.createdAt());
    }

    static FindingKey key(String key) {
        try {
            return FindingKey.of(key);
        } catch (IllegalArgumentException e) {
            throw ApiProblems.notFound("No finding " + key);
        }
    }
}
