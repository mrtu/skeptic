package dev.joao.skeptic.workflows.ask;

import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.model.FindingKey;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * What an {@code ASK} job answers (contract {@code NewJob.params}, finding-threads §2.1):
 * {@code {"target": "FINDING", "finding": "<key>", "message": "<id>"}}, all three required, nothing else.
 *
 * @param finding the finding whose thread the job answers in
 * @param message the user's message the job answers, a ULID
 */
public record AskParams(FindingKey finding, String message) {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The keys an ask's params have, all required. */
    public static final List<String> KEYS = List.of("finding", "message", "target");

    /** The only target this round answers on. A line or symbol question comes later (finding-threads Q7). */
    public static final String FINDING = "FINDING";

    public AskParams {
        if (!Ulid.isValid(message)) {
            throw new IllegalArgumentException("not a ULID: " + message);
        }
    }

    /** The parsed params, or why they are refused. */
    public sealed interface Parsed {
        record Valid(AskParams params) implements Parsed {}

        record Invalid(String reason) implements Parsed {}
    }

    /** The JSON the API enqueues an ask with, keys in order, so two posts of one message deduplicate. */
    public String toJson() {
        return JSON.writeValueAsString(JSON.createObjectNode()
                .put("target", FINDING)
                .put("finding", finding.value())
                .put("message", message));
    }

    /** Reads {@code params}. Any other key, a missing one, a wrong type or a target other than {@code FINDING} is refused. */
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
            return new Parsed.Invalid("unknown ask params " + unknown + ", expected " + KEYS);
        }
        for (String key : KEYS) {
            if (!root.path(key).isString()) {
                return new Parsed.Invalid("params." + key + " must be a string");
            }
        }
        String target = root.path("target").asString();
        if (!target.equals(FINDING)) {
            return new Parsed.Invalid("params.target must be FINDING: an ask answers on a finding's thread only");
        }
        String finding = root.path("finding").asString();
        String message = root.path("message").asString();
        if (!Ulid.isValid(finding)) {
            return new Parsed.Invalid("params.finding must be a finding key (a ULID)");
        }
        if (!Ulid.isValid(message)) {
            return new Parsed.Invalid("params.message must be a thread message id (a ULID)");
        }
        return new Parsed.Valid(new AskParams(FindingKey.of(finding), message));
    }
}
