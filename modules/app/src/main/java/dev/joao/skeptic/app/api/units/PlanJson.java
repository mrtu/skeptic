package dev.joao.skeptic.app.api.units;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.workflows.analyse.AnalysedPlan;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The contract's {@code Plan} from a stored plan. Ids, paths, PR numbers and SHAs are plain strings and numbers, as the
 * stored plan and ANA-2's golden serialiser write them, absent values are left out, and each unit's bundle is the
 * object its stored JSON holds. Each unit gains {@code findings} and {@code symbolsKnown}.
 */
final class PlanJson {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .changeDefaultPropertyInclusion(
                    i -> JsonInclude.Value.construct(JsonInclude.Include.NON_ABSENT, JsonInclude.Include.NON_ABSENT))
            .addMixIn(SymbolId.class, Value.class)
            .addMixIn(RepoPath.class, Value.class)
            .addMixIn(PrNumber.class, Value.class)
            .addMixIn(FindingKey.class, Value.class)
            .addMixIn(CommitSha.class, Hex.class)
            .build();

    /** Writes a value type as its value. */
    abstract static class Value {
        @JsonValue
        abstract Object value();
    }

    /** Writes a commit as its hex. */
    abstract static class Hex {
        @JsonValue
        abstract String hex();
    }

    private PlanJson() {}

    /**
     * The plan, each unit with the findings joined to it.
     *
     * @param findings the keys of the open findings each unit holds, by unit id. A unit without an entry holds none
     */
    static ObjectNode of(AnalysedPlan analysed, Map<String, List<FindingKey>> findings) {
        ObjectNode root = MAPPER.valueToTree(analysed.plan());
        ArrayNode units = (ArrayNode) root.get("units");
        List<ReviewUnit> planned = analysed.plan().units();
        for (int i = 0; i < planned.size(); i++) {
            ReviewUnit unit = planned.get(i);
            ObjectNode node = (ObjectNode) units.get(i);
            node.remove("bundleJson");
            try {
                JsonNode bundle = MAPPER.readTree(unit.bundleJson());
                if (bundle.isObject()) {
                    node.set("bundle", bundle);
                }
            } catch (JacksonException e) {
                // A bundle that can't be read is left out: the contract's bundle is optional
            }
            ArrayNode keys = node.putArray("findings");
            findings.getOrDefault(unit.id(), List.of()).forEach(k -> keys.add(k.value()));
            node.put("symbolsKnown", analysed.symbolsKnown(unit));
        }
        return root;
    }
}
