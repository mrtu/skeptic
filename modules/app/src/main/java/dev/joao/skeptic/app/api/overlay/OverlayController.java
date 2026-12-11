package dev.joao.skeptic.app.api.overlay;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.overlay.ProposalResult;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.overlay.propose.Conflict;
import dev.joao.skeptic.overlay.propose.ProposalChange;
import dev.joao.skeptic.overlay.propose.ProposalContext;
import dev.joao.skeptic.overlay.propose.ProposalStatus;
import dev.joao.skeptic.overlay.propose.Proposals;
import dev.joao.skeptic.overlay.propose.StoredProposal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The overlay write-back proposals (DESIGN §10, §13): list, approve, reject, edit and replace the learn, flow and flag
 * proposals OVL-2's store holds, and take a flow the user drew. Nothing here runs the overlay CLI or writes to
 * {@code repo-overlays}: approving enqueues an {@code OVERLAY_APPLY} job, which WF-6 handles.
 *
 * <p>Every write passes {@code LoopbackOnlyFilter} and needs the session token ({@code SessionTokenFilter} covers
 * every POST and PATCH under {@code /api}). Approve is refused unless the store's own re-validation is {@code ok}, so
 * nothing the overlay checkout's head does not hold, or a duplicate the user has not chosen to replace, is approved.
 * Without a proposal store (no overlay configured) every endpoint is 503 {@code OVERLAY_OFF} with the reason.
 */
@Slf4j
@RestController
@RequestMapping(path = "/api/overlay", produces = MediaType.APPLICATION_JSON_VALUE)
public class OverlayController {

    /** The edit body's fields, by the kinds whose payload has them. */
    static final Map<String, Set<ProposalKind>> EDITABLE = Map.of(
            "question", Set.of(ProposalKind.LEARN, ProposalKind.FLOW),
            "name", Set.of(ProposalKind.FLOW),
            "description", Set.of(ProposalKind.FLOW),
            "note", Set.of(ProposalKind.FLAG));

    /** Edit lengths, as the contract states them (OVL-2's {@code ProposalLimits} checks again). */
    static final Map<String, Integer> EDIT_MAX = Map.of("question", 500, "name", 200, "description", 300, "note", 2000);

    static final int REJECT_REASON_MAX = 1000;

    /** NewFlow fields that are not the payload. */
    static final Set<String> FLOW_REQUEST_KEYS = Set.of("pr", "head", "replace");

    /** NewFlow fields of the form before version 1, refused. */
    static final Set<String> OLD_FLOW_KEYS = Set.of("title", "commit");

    static final Set<String> OLD_STEP_KEYS = Set.of("symbol", "path", "computed");

    private final ObjectProvider<Proposals> proposals;
    private final OverlayFeature feature;
    private final PrSnapshots snapshots;
    private final ObjectProvider<JobQueue> jobs;
    private final ObjectProvider<JobHandlers> handlers;

    public OverlayController(
            ObjectProvider<Proposals> proposals,
            ObjectProvider<OverlayFeature> feature,
            PrSnapshots snapshots,
            ObjectProvider<JobQueue> jobs,
            ObjectProvider<JobHandlers> handlers) {
        this.proposals = proposals;
        this.feature = feature.getIfAvailable(() -> OverlayFeature.off("no overlay wiring"));
        this.snapshots = snapshots;
        this.jobs = jobs;
        this.handlers = handlers;
    }

    private Proposals store() {
        Proposals store = proposals.getIfAvailable();
        if (store == null) {
            throw OverlayProblems.overlayOff(feature.off().orElse("no proposal store"));
        }
        return store;
    }

    @GetMapping("/proposals")
    public List<ObjectNode> list(
            @RequestParam("status") Optional<String> status, @RequestParam("pr") Optional<String> pr) {
        Proposals store = store();
        Optional<ProposalStatus> wanted = status.map(OverlayController::status);
        List<StoredProposal> found;
        if (pr.isPresent()) {
            PrNumber number =
                    PrHeads.number(pr.get()).orElseThrow(() -> ApiProblems.badRequest("pr must be a PR number"));
            found = store.forPr(number).stream()
                    .filter(p -> wanted.isEmpty() || p.status() == wanted.get())
                    .toList();
        } else if (wanted.isPresent()) {
            found = store.list(wanted.get());
        } else {
            List<StoredProposal> all = new ArrayList<>();
            for (ProposalStatus s : ProposalStatus.values()) {
                all.addAll(store.list(s));
            }
            all.sort(Comparator.comparing(StoredProposal::createdAt).thenComparing(StoredProposal::id));
            found = all;
        }
        return ProposalJson.of(found);
    }

    private static ProposalStatus status(String text) {
        for (ProposalStatus s : ProposalStatus.values()) {
            if (s.key().equals(text)) {
                return s;
            }
        }
        throw ApiProblems.badRequest("status must be proposed, approved, applied or rejected");
    }

    /**
     * Approves when the store's validation, run again now, is {@code ok}, then enqueues the PR's
     * {@code OVERLAY_APPLY} job when a handler runs that type. Until WF-6 registers one, the proposal waits approved.
     */
    @PostMapping("/proposals/{id}/approve")
    public ObjectNode approve(@PathVariable("id") String id) {
        StoredProposal approved = changed(store().approve(id), "approve", Set.of(ProposalStatus.PROPOSED));
        log.info("Overlay proposal {} ({} in {}) approved", approved.id(), approved.kind(), approved.module());
        return ProposalJson.approved(approved, enqueueApply(approved));
    }

    private Optional<JobId> enqueueApply(StoredProposal approved) {
        JobHandlers registered = handlers.getIfAvailable();
        JobQueue queue = jobs.getIfAvailable();
        if (registered == null
                || queue == null
                || registered.handler(JobType.OVERLAY_APPLY).isEmpty()) {
            log.info("No OVERLAY_APPLY handler yet: proposal {} waits approved", approved.id());
            return Optional.empty();
        }
        // One apply per PR and head while queued: it applies every approved proposal of the PR (WF-6)
        EnqueueRequest request = new EnqueueRequest(
                JobType.OVERLAY_APPLY,
                OptionalInt.of(approved.context().pr().value()),
                approved.context().head().hex(),
                "{}",
                JobPriority.USER);
        return Optional.of(queue.enqueue(request).id());
    }

    @PostMapping("/proposals/{id}/reject")
    public ObjectNode reject(@PathVariable("id") String id, @RequestBody(required = false) @Nullable JsonNode body) {
        Optional<String> reason = rejectReason(body);
        StoredProposal rejected =
                changed(store().reject(id), "reject", Set.of(ProposalStatus.PROPOSED, ProposalStatus.APPROVED));
        // The store keeps no reason yet (an OVL request), so the log does. Untrusted text: logged as one quoted value
        log.info(
                "Overlay proposal {} rejected{}",
                rejected.id(),
                reason.map(r -> ": " + ProposalJson.JSON.writeValueAsString(r)).orElse(""));
        return ProposalJson.of(rejected);
    }

    private static Optional<String> rejectReason(@Nullable JsonNode body) {
        if (body == null || body.isNull()) {
            return Optional.empty();
        }
        if (!body.isObject()) {
            throw ApiProblems.badRequest("the body must be an object with an optional reason");
        }
        for (String key : body.propertyNames()) {
            if (!key.equals("reason")) {
                throw ApiProblems.badRequest("unknown field " + key + ", expected reason");
            }
        }
        JsonNode reason = body.path("reason");
        if (reason.isMissingNode() || reason.isNull()) {
            return Optional.empty();
        }
        if (!reason.isString()
                || reason.stringValue().codePointCount(0, reason.stringValue().length()) > REJECT_REASON_MAX) {
            throw ApiProblems.badRequest("reason must be text of at most " + REJECT_REASON_MAX + " characters");
        }
        return Optional.of(reason.stringValue());
    }

    /**
     * Changes the named text fields of the payload and lets the store validate it again. An approved proposal goes
     * back to proposed. The fields a kind has: {@link #EDITABLE}.
     */
    @PatchMapping("/proposals/{id}/edit")
    public ObjectNode edit(@PathVariable("id") String id, @RequestBody JsonNode body) {
        Proposals store = store();
        if (!body.isObject() || body.isEmpty()) {
            throw ApiProblems.badRequest("the body must name at least one of question, name, description or note");
        }
        StoredProposal current = store.get(id).orElseThrow(() -> ApiProblems.notFound("No overlay proposal " + id));
        ObjectNode payload = ProposalJson.object(current.payloadJson())
                .map(n -> (ObjectNode) n.deepCopy())
                .orElseGet(ProposalJson.JSON::createObjectNode);
        for (String key : body.propertyNames()) {
            Set<ProposalKind> kinds = EDITABLE.get(key);
            if (kinds == null) {
                throw ApiProblems.badRequest("unknown field " + key + ", expected question, name, description or note");
            }
            if (!kinds.contains(current.kind())) {
                throw ApiProblems.badRequest(
                        "a " + current.kind().name().toLowerCase(Locale.ROOT) + " proposal has no " + key);
            }
            JsonNode value = body.get(key);
            if (value == null || !value.isString()) {
                throw ApiProblems.badRequest(key + " must be text");
            }
            String text = value.stringValue();
            int length = text.codePointCount(0, text.length());
            int max = EDIT_MAX.getOrDefault(key, 0);
            if (length > max) {
                throw ApiProblems.badRequest(key + " must be at most " + max + " characters");
            }
            if (text.isEmpty() && key.equals("description")) {
                payload.remove(key);
            } else if (text.isEmpty()) {
                throw ApiProblems.badRequest(key + " must not be empty");
            } else {
                payload.put(key, text);
            }
        }
        StoredProposal edited = changed(
                store.edit(id, ProposalJson.JSON.writeValueAsString(payload)),
                "edit",
                Set.of(ProposalStatus.PROPOSED, ProposalStatus.APPROVED));
        return ProposalJson.of(edited);
    }

    @PostMapping("/proposals/{id}/replace")
    public ObjectNode replace(@PathVariable("id") String id) {
        return ProposalJson.of(changed(store().replace(id), "replace", Set.of(ProposalStatus.PROPOSED)));
    }

    /**
     * A flow the user drew ("Record this path"), validated by OVL-2's flow validator as the agent's is, with no job.
     * One that duplicates a flow of the module is refused unless {@code replace} is true, and then nothing is left
     * waiting: the stored proposal is rejected and the problem shows the existing flows.
     */
    @PostMapping("/flow")
    public ResponseEntity<ObjectNode> flow(@RequestBody JsonNode body) {
        Proposals store = store();
        if (!body.isObject()) {
            throw OverlayProblems.invalid("The flow must be a JSON object", List.of("the body is not an object"));
        }
        List<String> old = oldForm(body);
        if (!old.isEmpty()) {
            throw OverlayProblems.invalid(
                    "This is the flow form before version 1: send name, entry and steps with id and edge", old);
        }
        int pr = body.path("pr").isInt() ? body.path("pr").intValue() : 0;
        if (pr < 1) {
            throw OverlayProblems.invalid("pr is required", List.of("pr must be the PR the path was drawn in"));
        }
        JsonNode replaceNode = body.path("replace");
        if (!replaceNode.isMissingNode() && !replaceNode.isBoolean()) {
            throw OverlayProblems.invalid("replace must be true or false", List.of("replace must be true or false"));
        }
        boolean replace = replaceNode.isBoolean() && replaceNode.booleanValue();
        PrSnapshot snapshot = snapshot(pr, body.path("head"));
        String module = body.path("module").isString() ? body.path("module").stringValue() : "";
        ObjectNode payload = ((ObjectNode) body).deepCopy();
        FLOW_REQUEST_KEYS.forEach(payload::remove);
        ProposalContext context =
                new ProposalContext(Optional.empty(), snapshot.pr(), snapshot.mergeBase(), snapshot.head());
        ProposalResult result = store.submit(
                context,
                new OverlayProposal(
                        Optional.empty(), ProposalKind.FLOW, module, ProposalJson.JSON.writeValueAsString(payload)));
        String id = switch (result) {
            case ProposalResult.Rejected rejected ->
                throw OverlayProblems.invalid("The flow breaks the overlay's rules", rejected.reasons());
            case ProposalResult.Queued queued -> queued.id();
        };
        StoredProposal stored = store.get(id).orElseThrow(() -> ApiProblems.notFound("No overlay proposal " + id));
        List<Conflict> open = stored.validation().conflicts().stream()
                .filter(c -> !c.replaced())
                .toList();
        if (!open.isEmpty() && !replace) {
            store.reject(id);
            throw OverlayProblems.flowExists(open);
        }
        if (!open.isEmpty()) {
            ProposalChange change = store.replace(id);
            stored = switch (change) {
                case ProposalChange.Changed c -> c.proposal();
                case ProposalChange.Refused r -> r.proposal();
                case ProposalChange.NotFound n -> stored;
            };
        }
        log.info("Flow proposal {} drawn by the user in PR {} for {}", id, pr, stored.module());
        return ResponseEntity.status(HttpStatus.CREATED).body(ProposalJson.of(stored));
    }

    /** What in a NewFlow is the form before version 1. */
    private static List<String> oldForm(JsonNode body) {
        List<String> found = new ArrayList<>();
        for (String key : OLD_FLOW_KEYS) {
            if (body.has(key)) {
                found.add(key + " is the form before version 1" + (key.equals("title") ? ": send name" : ""));
            }
        }
        int index = 0;
        for (JsonNode step : body.path("steps")) {
            index++;
            for (String key : OLD_STEP_KEYS) {
                if (step.has(key)) {
                    found.add("step " + index + ": " + key + " is the form before version 1"
                            + (key.equals("symbol") ? ": send id and edge" : key.equals("path") ? ": send file" : ""));
                }
            }
        }
        return found;
    }

    private PrSnapshot snapshot(int pr, JsonNode head) {
        PrNumber number = PrNumber.of(pr);
        if (head.isMissingNode() || head.isNull()) {
            return snapshots.latest(number).orElseThrow(() -> OverlayProblems.prNotSynced(pr));
        }
        Optional<CommitSha> sha = head.isString() ? PrHeads.sha(head.stringValue()) : Optional.empty();
        if (sha.isEmpty()) {
            throw OverlayProblems.invalid("head is not a commit", List.of("head must be a 40 character commit SHA"));
        }
        if (snapshots.latest(number).isEmpty()) {
            throw OverlayProblems.prNotSynced(pr);
        }
        return snapshots
                .at(number, sha.get())
                .orElseThrow(() -> ApiProblems.notFound(
                        "PR " + pr + " has no synced head " + sha.get().hex()));
    }

    /**
     * The proposal after a change, or the problem: 404 for an unknown id, 409 {@code PROPOSAL_DECIDED} when its status
     * is not one the change needs, {@code PROPOSAL_NOT_OK} for an approve whose validation is not {@code ok},
     * {@code REPLACE_REFUSED} for a replace with nothing to replace, else {@code PROPOSAL_CHANGED}.
     */
    private static StoredProposal changed(ProposalChange change, String what, Set<ProposalStatus> from) {
        return switch (change) {
            case ProposalChange.Changed c -> c.proposal();
            case ProposalChange.NotFound n -> throw ApiProblems.notFound("No overlay proposal " + n.id());
            case ProposalChange.Refused r -> throw refusal(r, what, from);
        };
    }

    private static ErrorResponseException refusal(ProposalChange.Refused r, String what, Set<ProposalStatus> from) {
        StoredProposal p = r.proposal();
        String detail = "Can't " + what + " overlay proposal " + p.id() + ": " + r.reason();
        if (!from.contains(p.status())) {
            return OverlayProblems.refused(OverlayProblems.PROPOSAL_DECIDED, detail, p, List.of());
        }
        if (what.equals("approve") && !p.validation().ok()) {
            return OverlayProblems.refused(
                    OverlayProblems.PROPOSAL_NOT_OK, detail, p, ProposalJson.reasons(p.validation()));
        }
        if (what.equals("replace")) {
            return OverlayProblems.refused(OverlayProblems.REPLACE_REFUSED, detail, p, List.of());
        }
        return OverlayProblems.refused(OverlayProblems.PROPOSAL_CHANGED, detail, p, List.of());
    }
}
