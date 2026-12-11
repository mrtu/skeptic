package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.overlay.propose.Conflict;
import dev.joao.skeptic.overlay.propose.Validation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** A {@link Validation} as stored in {@code validation_json}. */
final class ValidationJson {
    private ValidationJson() {}

    static String write(Validation v) {
        ObjectNode out = Json.MAPPER.createObjectNode();
        v.checkedAt().ifPresent(c -> out.put("checkedAt", c.hex()));
        ArrayNode problems = out.putArray("problems");
        v.problems().forEach(problems::add);
        ArrayNode notRun = out.putArray("notRun");
        v.notRun().forEach(notRun::add);
        ArrayNode conflicts = out.putArray("conflicts");
        for (Conflict c : v.conflicts()) {
            ObjectNode node = conflicts.addObject();
            node.put("what", c.what());
            node.put("existing", c.existing());
            node.put("replaced", c.replaced());
        }
        v.normalized().ifPresent(n -> out.put("normalized", n));
        ObjectNode shown = out.putObject("shown");
        v.shown().forEach(shown::put);
        return Json.MAPPER.writeValueAsString(out);
    }

    static Validation read(String json) {
        JsonNode node = Json.MAPPER.readTree(json);
        List<Conflict> conflicts = new ArrayList<>();
        for (JsonNode c : node.path("conflicts")) {
            conflicts.add(new Conflict(
                    c.path("what").asString(),
                    c.path("existing").asString(),
                    c.path("replaced").asBoolean()));
        }
        Map<String, String> shown = new LinkedHashMap<>();
        node.path("shown")
                .properties()
                .forEach(e -> shown.put(e.getKey(), e.getValue().asString()));
        return new Validation(
                text(node, "checkedAt").map(CommitSha::of),
                strings(node.path("problems")),
                strings(node.path("notRun")),
                conflicts,
                text(node, "normalized"),
                shown);
    }

    private static Optional<String> text(JsonNode node, String key) {
        JsonNode value = node.path(key);
        return value.isString() ? Optional.of(value.stringValue()) : Optional.empty();
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }
}
