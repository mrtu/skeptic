package dev.joao.skeptic.workflows.review;

import java.util.List;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The model and effort a review runs with: the job's {@code params} ({@code {"effort": "low", "model": "..."}}, both
 * optional, any other key refused), else the settings (contract {@code NewJob.params}, DESIGN §5.4). And what the user
 * wrote for this review ({@code context}, UX §3.5), which reaches the agent through the addendum only, never the
 * prompt.
 *
 * @param context the user's context, trimmed. Empty when absent or blank. Untrusted text
 */
public record ReviewParams(String model, String effort, Optional<String> context) {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The keys a review's params may have (contract {@code NewJob.params}). */
    public static final List<String> KEYS = List.of("context", "effort", "model");

    /** The longest {@code context}, in characters after trimming, as the API checks it (UX §3.5). */
    public static final int CONTEXT_LIMIT = 2_000;

    /** A choice with no user context. */
    public ReviewParams(String model, String effort) {
        this(model, effort, Optional.empty());
    }

    /** The parsed params, or why they are refused. */
    public sealed interface Parsed {
        record Valid(ReviewParams params) implements Parsed {}

        record Invalid(String reason) implements Parsed {}
    }

    /**
     * Reads {@code params}. The effort must be one of {@link ReviewSettings#EFFORTS} and the model one of
     * {@link ReviewSettings#allowedModels()}. The context must be a string of at most {@value #CONTEXT_LIMIT}
     * characters after trimming, a blank one being none. Any other key is refused, so a misspelt one ({@code efort})
     * doesn't run silently with the default. A blank {@code params} is the settings' defaults.
     */
    public static Parsed parse(String params, ReviewSettings settings) {
        if (params.isBlank()) {
            return new Parsed.Valid(new ReviewParams(settings.model(), settings.effort()));
        }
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
            return new Parsed.Invalid("unknown review params " + unknown + ", expected " + KEYS);
        }
        Optional<String> effort = text(root, "effort");
        Optional<String> model = text(root, "model");
        Optional<String> context = text(root, "context");
        if (root.has("effort") && effort.isEmpty()) {
            return new Parsed.Invalid("params.effort must be a string");
        }
        if (root.has("model") && model.isEmpty()) {
            return new Parsed.Invalid("params.model must be a string");
        }
        if (root.has("context") && context.isEmpty()) {
            return new Parsed.Invalid("params.context must be a string");
        }
        if (effort.isPresent() && !ReviewSettings.EFFORTS.contains(effort.get())) {
            return new Parsed.Invalid("params.effort must be one of " + ReviewSettings.EFFORTS);
        }
        if (model.isPresent() && !settings.allowedModels().contains(model.get())) {
            return new Parsed.Invalid("params.model must be one of "
                    + settings.allowedModels().stream().sorted().toList()
                    + " (skeptic.review.allowed-models)");
        }
        Optional<String> trimmed = context.map(String::strip).filter(c -> !c.isEmpty());
        if (trimmed.isPresent()) {
            int length = trimmed.get().codePointCount(0, trimmed.get().length());
            if (length > CONTEXT_LIMIT) {
                return new Parsed.Invalid(
                        "params.context must be at most 2,000 characters after trimming, it has " + length);
            }
        }
        return new Parsed.Valid(
                new ReviewParams(model.orElse(settings.model()), effort.orElse(settings.effort()), trimmed));
    }

    private static Optional<String> text(JsonNode root, String field) {
        JsonNode node = root.get(field);
        return node != null && node.isString() ? Optional.of(node.asString()) : Optional.empty();
    }
}
