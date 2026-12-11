package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.app.api.findings.FindingJson.ClosedEditJson;
import dev.joao.skeptic.app.api.findings.FindingJson.PendingEditJson;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * The user's decision on an agent's proposal (THR §3.1, §6): {@code POST /api/edits/{id}/accept} and {@code
 * /reject}. The agent's changes are only proposals: nothing changes until the user accepts one, which makes it an
 * ordinary pending edit by the user, exported like any other.
 *
 * <ul>
 *   <li>Accept: every rule of a user's edit, {@code HUMAN_PASS_UNSUPPORTED} while the linter takes no human pass, 409
 *       {@code PROPOSAL_STALE} for a finding that changed since unless {@code confirmStale}, {@code
 *       REOPEN_NEEDS_NEW_ID} for a reopen the linter cannot take under its id, its errors naming the way out.
 *   <li>Both: 409 {@code PROPOSAL_DECIDED} for an edit that is no proposal waiting, 404 for an unknown id.
 * </ul>
 */
@RestController
public class ProposalsController {

    /** The problem code of an edit that is no proposal waiting: accepted, rejected, lapsed or the user's own. */
    public static final String PROPOSAL_DECIDED = "PROPOSAL_DECIDED";

    /** The findings module's words for an edit that is no proposal waiting. */
    static final String NOT_WAITING = "not a proposal waiting";

    /** The accept's confirmation that the user saw what changed. */
    static final String CONFIRM_STALE = "confirmStale";

    /** The digest of the differences the user saw ({@link PendingEdits#staleDigest}), in the body and the 409. */
    public static final String STALE_DIGEST = "staleDigest";

    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    private final PendingEdits edits;
    private final HumanPassGate gate;
    private final FindingExtras extras;

    public ProposalsController(PendingEdits edits, HumanPassGate gate, FindingExtras extras) {
        this.edits = edits;
        this.gate = gate;
        this.extras = extras;
    }

    /**
     * Accepts a proposal: it becomes the user's pending edit. With {@code confirmStale} and the {@code staleDigest} of
     * the differences the user was shown, a proposal whose differences moved since is {@code PROPOSAL_STALE} again
     * (C-1). Every {@code PROPOSAL_STALE} carries the current differences' digest, to send back once shown.
     */
    @PostMapping(path = "/api/edits/{id}/accept", produces = MediaType.APPLICATION_JSON_VALUE)
    public PendingEditJson accept(
            @PathVariable("id") String id, @RequestBody(required = false) @Nullable JsonNode body) {
        Map<String, JsonNode> fields = fields(body, Set.of(CONFIRM_STALE, STALE_DIGEST));
        boolean confirmStale = Optional.ofNullable(fields.get(CONFIRM_STALE))
                .map(v -> {
                    if (!v.isBoolean()) {
                        throw ApiProblems.badRequest("confirmStale must be true or false");
                    }
                    return v.asBoolean();
                })
                .orElse(false);
        Optional<String> digest = Optional.ofNullable(fields.get(STALE_DIGEST)).map(v -> {
            if (!v.isString() || !DIGEST.matcher(v.asString()).matches()) {
                throw ApiProblems.badRequest("staleDigest must be 64 lower-case hex digits");
            }
            return v.asString();
        });
        EditId edit = edit(id);
        EditsController.open(gate);
        EditOutcome outcome = edits.accept(edit, EditsController.BY, confirmStale, digest);
        if (outcome instanceof EditOutcome.Refused refused
                && refused.code().filter(EditOutcome.PROPOSAL_STALE::equals).isPresent()) {
            throw stale(edit, refused);
        }
        return PendingEditJson.of(decided(outcome), extras.reopenAs());
    }

    /** The 409 of a stale proposal, with the digest of what changed as it stands now. */
    private ErrorResponseException stale(EditId edit, EditOutcome.Refused refused) {
        ErrorResponseException problem = WorkspaceProblems.withErrors(
                HttpStatus.CONFLICT, String.join("; ", refused.reasons()), refused.reasons());
        problem.getBody().setProperty(ApiProblems.CODE, EditOutcome.PROPOSAL_STALE);
        edits.proposal(edit)
                .ifPresent(
                        p -> problem.getBody().setProperty(STALE_DIGEST, PendingEdits.staleDigest(p.changedSince())));
        return problem;
    }

    /** Rejects a proposal, keeping the user's reason. */
    @PostMapping(path = "/api/edits/{id}/reject", produces = MediaType.APPLICATION_JSON_VALUE)
    public ClosedEditJson reject(
            @PathVariable("id") String id, @RequestBody(required = false) @Nullable JsonNode body) {
        Optional<String> reason = only(body, "reason").map(v -> {
            if (!v.isString() || v.asString().isEmpty()) {
                throw ApiProblems.badRequest("reason must be a string of 1 to 1,000 characters");
            }
            return v.asString();
        });
        EditId edit = edit(id);
        PendingEdit rejected = decided(edits.reject(edit, EditsController.BY, reason));
        return edits.closed(rejected.finding()).stream()
                .filter(c -> c.edit().id().equals(edit))
                .findFirst()
                .map(c -> ClosedEditJson.of(c, extras.reopenAs()))
                .orElseThrow(() -> new IllegalStateException("the rejected proposal " + id + " is not closed"));
    }

    /** The one field the body may carry, absent for no body or an empty object. Anything else is a 400. */
    private static Optional<JsonNode> only(@Nullable JsonNode body, String field) {
        return Optional.ofNullable(fields(body, Set.of(field)).get(field));
    }

    /** The fields the body carries, none of them unknown, empty for no body. Anything else is a 400. */
    private static Map<String, JsonNode> fields(@Nullable JsonNode body, Set<String> allowed) {
        if (body == null || body.isNull()) {
            return Map.of();
        }
        if (!body.isObject()) {
            throw ApiProblems.badRequest("The body is an object");
        }
        List<String> unknown = body.propertyNames().stream()
                .filter(name -> !allowed.contains(name))
                .sorted()
                .map(name -> "unknown field " + name)
                .toList();
        if (!unknown.isEmpty()) {
            throw WorkspaceProblems.withErrors(HttpStatus.BAD_REQUEST, String.join("; ", unknown), unknown);
        }
        Map<String, JsonNode> out = new HashMap<>();
        for (String name : allowed) {
            JsonNode value = body.get(name);
            if (value != null) {
                out.put(name, value);
            }
        }
        return out;
    }

    private static EditId edit(String id) {
        try {
            return EditId.of(id);
        } catch (IllegalArgumentException e) {
            throw ApiProblems.notFound("No edit " + id);
        }
    }

    /**
     * The edit decided, or the refusal: an edit that is no proposal waiting is {@code PROPOSAL_DECIDED}, the rest as
     * any edit's refusal, with the module's code.
     */
    static PendingEdit decided(EditOutcome outcome) {
        if (outcome instanceof EditOutcome.Refused refused
                && refused.refusal() == EditOutcome.Refusal.CONFLICT
                && refused.code().isEmpty()
                && refused.reasons().stream().anyMatch(r -> r.contains(NOT_WAITING))) {
            ErrorResponseException problem = WorkspaceProblems.refusal(
                    PROPOSAL_DECIDED, "The edit is no proposal waiting for a decision", refused.reasons());
            throw problem;
        }
        return EditsController.recorded(outcome);
    }
}
