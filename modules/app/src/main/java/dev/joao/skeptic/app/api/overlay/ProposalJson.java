package dev.joao.skeptic.app.api.overlay;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.overlay.propose.Conflict;
import dev.joao.skeptic.overlay.propose.StoredProposal;
import dev.joao.skeptic.overlay.propose.Validation;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The contract's {@code Proposal}, {@code ProposalValidation} and {@code ProposalConflict}. Payloads, validation text
 * and conflicts are untrusted: they go out as JSON values, never interpreted.
 */
final class ProposalJson {
    static final JsonMapper JSON = JsonMapper.builder().build();

    private ProposalJson() {}

    static ObjectNode of(StoredProposal p) {
        ObjectNode out = JSON.createObjectNode();
        out.put("id", p.id());
        p.context().job().ifPresent(job -> out.put("job", job.value()));
        out.put("pr", p.context().pr().value());
        out.put("base", p.context().base().hex());
        out.put("head", p.context().head().hex());
        out.put("kind", p.kind().name());
        out.put("module", p.module());
        out.set("payload", object(p.payloadJson()).orElseGet(JSON::createObjectNode));
        out.set("validation", validation(p.validation()));
        out.put("status", p.status().key());
        out.put("replace", p.replace());
        out.put("createdAt", p.createdAt().toString());
        p.decidedAt().ifPresent(at -> out.put("decidedAt", at.toString()));
        p.appliedCommit().map(CommitSha::hex).ifPresent(sha -> out.put("appliedCommit", sha));
        return out;
    }

    /** {@link #of} with the OVERLAY_APPLY job an approve enqueued. */
    static ObjectNode approved(StoredProposal p, Optional<JobId> applyJob) {
        ObjectNode out = of(p);
        applyJob.ifPresent(job -> out.put("applyJob", job.value()));
        return out;
    }

    static List<ObjectNode> of(List<StoredProposal> proposals) {
        return proposals.stream().map(ProposalJson::of).toList();
    }

    static ObjectNode validation(Validation v) {
        ObjectNode out = JSON.createObjectNode();
        out.put("ok", v.ok());
        out.put("outcome", v.outcome().name());
        ArrayNode errors = out.putArray("errors");
        v.problems().forEach(errors::add);
        ArrayNode notRun = out.putArray("notRun");
        v.notRun().forEach(notRun::add);
        out.set("conflicts", conflicts(v.conflicts()));
        ObjectNode shown = out.putObject("shown");
        v.shown().forEach(shown::put);
        v.checkedAt().ifPresent(sha -> out.put("checkedAt", sha.hex()));
        v.normalized().flatMap(ProposalJson::object).ifPresent(n -> out.set("normalized", n));
        return out;
    }

    static ArrayNode conflicts(List<Conflict> conflicts) {
        ArrayNode out = JSON.createArrayNode();
        for (Conflict c : conflicts) {
            out.addObject().put("what", c.what()).put("existing", c.existing()).put("replaced", c.replaced());
        }
        return out;
    }

    /**
     * Why a validation is not {@code ok}, in the words the user acts on: the errors, the checks that did not run and
     * the conflicts not replaced.
     */
    static List<String> reasons(Validation v) {
        var out = new java.util.ArrayList<String>(v.problems());
        out.addAll(v.notRun());
        v.conflicts().stream()
                .filter(c -> !c.replaced())
                .forEach(c -> out.add("duplicates the existing " + c.what() + ": replace it or edit the proposal"));
        return out;
    }

    /** A stored JSON object, or empty when the text is not one. */
    static Optional<JsonNode> object(String json) {
        try {
            JsonNode node = JSON.readTree(json);
            return node != null && node.isObject() ? Optional.of(node) : Optional.empty();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
