package dev.joao.skeptic.workflows.explain;

import dev.joao.skeptic.core.id.Ulid;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * What an {@code EXPLAIN} job runs (AI-9): {@code {"request": "<id>"}}, the explanation the user asked for through
 * {@code POST /api/prs/{n}/explain}, required, nothing else. A job whose request was not written by that API, or was
 * claimed before, never runs.
 *
 * @param request the explanation's id, a ULID
 */
public record ExplainParams(String request) {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The keys an explanation's params have, all required. */
    public static final List<String> KEYS = List.of("request");

    public ExplainParams {
        if (!Ulid.isValid(request)) {
            throw new IllegalArgumentException("not a ULID: " + request);
        }
    }

    /** The parsed params, or why they are refused. */
    public sealed interface Parsed {
        record Valid(ExplainParams params) implements Parsed {}

        record Invalid(String reason) implements Parsed {}
    }

    /** The JSON the API enqueues an explanation with. */
    public String toJson() {
        return JSON.writeValueAsString(JSON.createObjectNode().put("request", request));
    }

    /** Reads {@code params}. Any other key, a missing one or a wrong type is refused. */
    public static Parsed parse(String params) {
        JsonNode root;
        try {
            root = JSON.readTree(params);
        } catch (JacksonException e) {
            return new Parsed.Invalid("the job's params are not JSON");
        }
        if (root == null || !root.isObject()) {
            return new Parsed.Invalid("the job's params must be a JSON object");
        }
        List<String> unknown = root.propertyNames().stream()
                .filter(name -> !KEYS.contains(name))
                .sorted()
                .toList();
        if (!unknown.isEmpty()) {
            return new Parsed.Invalid("unknown explain params " + unknown + ", expected " + KEYS);
        }
        if (!root.path("request").isString()
                || !Ulid.isValid(root.path("request").asString())) {
            return new Parsed.Invalid("params.request must be an explanation id (a ULID)");
        }
        return new Parsed.Valid(new ExplainParams(root.path("request").asString()));
    }
}
