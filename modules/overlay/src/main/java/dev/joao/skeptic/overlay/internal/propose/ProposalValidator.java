package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.overlay.internal.apply.CliArgs;
import dev.joao.skeptic.overlay.propose.ProposalContext;
import dev.joao.skeptic.overlay.propose.ProposalSources;
import dev.joao.skeptic.overlay.propose.Validation;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * Validates one proposal of any kind against the overlay checkout's head (DESIGN §10): the payload is a JSON object,
 * its module is the proposal's and one the overlay has, then the kind's own rules. Reads only.
 */
public final class ProposalValidator {
    private final ProposalSources sources;

    public ProposalValidator(ProposalSources sources) {
        this.sources = sources;
    }

    /**
     * Validates the payload of a proposal of the kind for the module, in the context's PR.
     *
     * @param module the proposal's module, which the payload's {@code module} must name
     * @param replace whether the user chose to replace the conflicts
     */
    public Validation validate(
            ProposalContext context, ProposalKind kind, String module, String payloadJson, boolean replace) {
        Check check = new Check(sources, context, module, replace);
        Optional<JsonNode> payload = Json.object(payloadJson);
        if (payload.isEmpty()) {
            check.problems.add(
                    "the proposal is not a JSON object of at most " + Json.MAX_PAYLOAD_CHARS + " characters");
            return check.result();
        }
        if (!module(check, payload.get())) {
            return check.result();
        }
        try {
            switch (kind) {
                case FINDING -> FindingValidator.validate(check, payload.get());
                case LEARN -> LearnValidator.validate(check, payload.get());
                case FLOW -> FlowValidator.validate(check, payload.get());
                case FLAG -> FlagValidator.validate(check, payload.get());
            }
        } catch (IndexBusyException e) {
            check.normalized = Optional.empty();
            check.notRun.add("the index was busy, so the checks against it did not finish. They run again on approve");
        }
        return check.result();
    }

    private boolean module(Check check, JsonNode payload) {
        Optional<String> named =
                check.fields.text(payload, "module", "module", sources.limits().identifier(), true);
        if (named.isEmpty()) {
            return false;
        }
        if (!named.get().equals(check.module)) {
            check.problems.add("module " + Fields.quote(named.get()) + " is not the proposal's module "
                    + Fields.quote(check.module));
            return false;
        }
        if (CliArgs.problem(check.module).isPresent()
                || !sources.reader().modules().contains(check.module)) {
            check.problems.add("module " + Fields.quote(check.module) + " is not an overlay module. Give its directory"
                    + " as the overlay tool shows it, e.g. polymon/handlers, or . for the root");
            return false;
        }
        return true;
    }
}
