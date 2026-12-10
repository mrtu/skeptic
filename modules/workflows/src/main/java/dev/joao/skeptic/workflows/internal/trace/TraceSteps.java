package dev.joao.skeptic.workflows.internal.trace;

import dev.joao.skeptic.ai.runner.PriceTable;
import dev.joao.skeptic.ai.stream.AssistantMessageEvent;
import dev.joao.skeptic.ai.stream.AssistantMessageEvent.TextBlock;
import dev.joao.skeptic.ai.stream.AssistantMessageEvent.ToolUseBlock;
import dev.joao.skeptic.ai.stream.ResultEvent;
import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.ai.stream.SystemInitEvent;
import dev.joao.skeptic.ai.stream.UnknownEvent;
import dev.joao.skeptic.ai.stream.UserMessageEvent;
import dev.joao.skeptic.workflows.internal.trace.TraceStep.Kind;
import dev.joao.skeptic.workflows.internal.trace.TraceStep.Outcome;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

/**
 * Builds the live agent view's steps from the parsed stream of one {@code claude} call (UX §4), one event at a time.
 * Not thread-safe: the runner calls its listener from one reader thread.
 *
 * <ul>
 *   <li>A {@code tool_use} is a {@code tool-use} event ({@code TOOL}), or a {@code submission} event
 *       ({@code SUBMISSION}) for Skeptic's {@code submit_*} tools, with a target derived per tool. Its
 *       {@code tool_result} is a {@code tool-result} event with the same {@code toolUseId} and the outcome.
 *   <li>Assistant text is a {@code text} event ({@code TEXT}) with its first {@value #TEXT_MAX} characters. Thinking
 *       is never shown.
 *   <li>Each assistant message's usage is a {@code usage} event ({@code USAGE}) with cumulative tokens and a cost
 *       estimated from {@link TracePrices}, {@code estimated: true}. The {@code result} event ({@code RESULT})
 *       carries the real cost, {@code estimated: false}, and the turn count.
 * </ul>
 *
 * <p>A turn is one model response: it starts at the first assistant event, after a {@code user} event, or with a new
 * message id. Real streams repeat a message's usage on each of its content blocks, so the latest usage of a turn
 * counts once. Every string is untrusted: tool names and ids are cut to safe tokens, other text goes through
 * {@link TraceText}, paths through {@link RunPaths}, and no tool input is shown beyond the target.
 */
public final class TraceSteps {

    /** The longest tool name shown, as a token of {@code [A-Za-z0-9_.:-]}. */
    public static final int TOOL_MAX = 80;
    /** The longest {@code toolUseId}, as a token of {@code [A-Za-z0-9_-]}. */
    public static final int TOOL_USE_ID_MAX = 128;
    /** The longest finding id, as a token of {@code [A-Za-z0-9_.:-]}. */
    public static final int FINDING_ID_MAX = 64;
    /** The longest target. */
    public static final int TARGET_MAX = 300;
    /** The longest pattern of a {@code Grep} or {@code Glob}, before its path is added. */
    public static final int PATTERN_MAX = 200;
    /** The longest {@code Bash} command line shown. */
    public static final int BASH_MAX = 120;
    /** The longest assistant text shown. */
    public static final int TEXT_MAX = 200;
    /** The longest hint kind or disposition shown. */
    public static final int LABEL_MAX = 64;

    /** Skeptic's MCP tools are named {@code mcp__skeptic__<tool>} by {@code claude}. */
    static final String SKEPTIC_TOOL = "mcp__skeptic__";

    private static final Pattern UNSAFE_NAME = Pattern.compile("[^A-Za-z0-9_.:-]");
    private static final Pattern UNSAFE_ID = Pattern.compile("[^A-Za-z0-9_-]");

    private final TracePrices prices;

    private RunPaths paths = RunPaths.unknown();
    private String initModel = "";

    private int turn;
    private String turnMessage = "";
    private boolean userSinceAssistant = true;

    /** Usage of the turns before this one. */
    private long doneIn;

    private long doneOut;
    private double doneCost;
    private boolean priced = true;

    /** The latest usage of this turn. */
    private long turnIn;

    private long turnOut;
    private double turnCost;
    private boolean turnPriced = true;

    private Optional<TraceStep> lastUsage = Optional.empty();

    /** Open {@code tool_use}s by id, until their result. */
    private final Map<String, TraceStep> open = new HashMap<>();
    /** {@code tool_use} ids {@code system/permission_denied} named, until their result. */
    private final Set<String> denied = new HashSet<>();

    public TraceSteps(TracePrices prices) {
        this.prices = prices;
    }

    /** A step and the job event that carries it. */
    public record Emitted(String type, String summary, TraceStep step) {}

    /** The steps one stream event makes, in order. Never throws on odd input: it shows less. */
    public List<Emitted> on(StreamEvent event) {
        return switch (event) {
            case SystemInitEvent init -> {
                paths = RunPaths.fromWorkingDirectory(init.rawJson().path("cwd").asString(""));
                initModel = init.model();
                yield List.of();
            }
            case AssistantMessageEvent assistant -> assistant(assistant);
            case UserMessageEvent user -> user(user);
            case ResultEvent result -> List.of(result(result));
            case UnknownEvent unknown -> {
                if (unknown.subtype().equals(Optional.of("permission_denied"))) {
                    denied.add(id(unknown.rawJson().path("tool_use_id").asString("")));
                }
                yield List.of();
            }
            default -> List.of();
        };
    }

    /** Agent turns so far. */
    public int turns() {
        return turn;
    }

    private List<Emitted> assistant(AssistantMessageEvent event) {
        String message = event.messageId();
        if (turn == 0 || userSinceAssistant || (!message.isEmpty() && !message.equals(turnMessage))) {
            startTurn(message);
        }
        List<Emitted> steps = new ArrayList<>();
        for (AssistantMessageEvent.ContentBlock block : event.content()) {
            if (block instanceof ToolUseBlock tool) {
                steps.add(toolUse(tool));
            } else if (block instanceof TextBlock text) {
                TraceText.clean(text.text(), TEXT_MAX)
                        .ifPresent(t -> steps.add(new Emitted(
                                "text",
                                "assistant text",
                                TraceStep.of(turn, Kind.TEXT).withTarget(Optional.of(t), Optional.empty()))));
            }
        }
        usage(event.rawJson().path("message")).ifPresent(steps::add);
        return steps;
    }

    private void startTurn(String message) {
        doneIn += turnIn;
        doneOut += turnOut;
        doneCost += turnCost;
        priced &= turnPriced;
        turnIn = 0;
        turnOut = 0;
        turnCost = 0;
        turnPriced = true;
        turn++;
        turnMessage = message;
        userSinceAssistant = false;
    }

    private Optional<Emitted> usage(JsonNode message) {
        JsonNode usage = message.path("usage");
        if (!usage.isObject()) {
            return Optional.empty();
        }
        long input = tokens(usage, "input_tokens");
        long cacheWrite = tokens(usage, "cache_creation_input_tokens");
        long cacheRead = tokens(usage, "cache_read_input_tokens");
        long output = tokens(usage, "output_tokens");
        turnIn = input + cacheWrite + cacheRead;
        turnOut = output;
        String model = message.path("model").asString("");
        Optional<PriceTable.Price> price = prices.of(model.isEmpty() ? initModel : model);
        turnPriced = price.isPresent();
        turnCost = price.map(p -> TracePrices.cost(p, input, output, cacheWrite, cacheRead))
                .orElse(0.0);
        long tokensIn = doneIn + turnIn;
        long tokensOut = doneOut + turnOut;
        // Rounded to a billionth of a dollar, so that float noise doesn't show
        OptionalDouble cost = priced && turnPriced
                ? OptionalDouble.of(Math.round((doneCost + turnCost) * 1e9) / 1e9)
                : OptionalDouble.empty();
        TraceStep step = TraceStep.of(turn, Kind.USAGE).withUsage(tokensIn, tokensOut, cost, true);
        if (lastUsage.isPresent() && lastUsage.get().equals(step)) {
            // The same message's usage again, on its next content block
            return Optional.empty();
        }
        lastUsage = Optional.of(step);
        String summary = "tokens in " + tokensIn + ", out " + tokensOut
                + (cost.isPresent() ? String.format(Locale.ROOT, ", est. $%.4f", cost.getAsDouble()) : "");
        return Optional.of(new Emitted("usage", summary, step));
    }

    private static long tokens(JsonNode usage, String field) {
        return Math.max(0, usage.path(field).asLong(0));
    }

    private Emitted toolUse(ToolUseBlock block) {
        String name = name(block.name());
        String id = id(block.id());
        JsonNode input = block.input().isObject() ? block.input() : MissingNode.getInstance();
        Kind kind = Kind.TOOL;
        Optional<String> target = Optional.empty();
        Optional<String> findingId = Optional.empty();
        switch (block.name()) {
            case "Read", "Edit", "Write" -> target = path(text(input, "file_path"));
            case "Grep", "Glob" -> target = pattern(input);
            case "Bash" -> target = TraceText.firstLine(text(input, "command"), BASH_MAX);
            case "Skill" -> target = TraceText.clean(text(input, "skill"), TARGET_MAX);
            case SKEPTIC_TOOL + "submit_finding" -> {
                kind = Kind.SUBMISSION;
                findingId = findingId(text(input, "id"));
                target = TraceText.clean(text(input, "id") + " " + text(input, "title"), TARGET_MAX);
            }
            case SKEPTIC_TOOL + "submit_hint" -> {
                kind = Kind.SUBMISSION;
                target = TraceText.clean(text(input, "kind"), LABEL_MAX);
            }
            case SKEPTIC_TOOL + "submit_disposition" -> {
                kind = Kind.SUBMISSION;
                findingId = findingId(text(input, "id"));
                target = TraceText.clean(
                        TraceText.cut(text(input, "id"), FINDING_ID_MAX) + " "
                                + TraceText.cut(text(input, "disposition"), LABEL_MAX),
                        TARGET_MAX);
            }
            default -> {
                // Other MCP tools and any other tool: the name only
            }
        }
        TraceStep step = TraceStep.of(turn, kind).withTool(id, name).withTarget(target, findingId);
        if (!id.isEmpty()) {
            open.put(id, step);
        }
        return new Emitted(kind == Kind.SUBMISSION ? "submission" : "tool-use", name, step);
    }

    private Optional<String> path(String raw) {
        return raw.isBlank() ? Optional.empty() : TraceText.clean(paths.show(TraceText.strip(raw)), TARGET_MAX);
    }

    /** {@code <pattern>} or {@code <pattern> in <path>}, the pattern cut first so that the path shows. */
    private Optional<String> pattern(JsonNode input) {
        Optional<String> pattern = TraceText.clean(text(input, "pattern"), PATTERN_MAX);
        Optional<String> path = path(text(input, "path"));
        String joined = pattern.orElse("") + path.map(p -> " in " + p).orElse("");
        return TraceText.clean(joined.strip(), TARGET_MAX);
    }

    private List<Emitted> user(UserMessageEvent event) {
        userSinceAssistant = true;
        List<Emitted> steps = new ArrayList<>();
        for (UserMessageEvent.ToolResultBlock result : event.content()) {
            String id = id(result.toolUseId());
            Outcome outcome = denied.remove(id) ? Outcome.DENIED : result.isError() ? Outcome.ERROR : Outcome.OK;
            // A result whose tool_use was not seen (or had no id) still shows its outcome
            TraceStep used = id.isEmpty() ? null : open.remove(id);
            TraceStep step =
                    (used != null ? used : TraceStep.of(turn, Kind.TOOL).withToolUseId(id)).withOutcome(outcome);
            String summary = step.tool().orElse("tool") + " " + outcome.name().toLowerCase(Locale.ROOT);
            steps.add(new Emitted("tool-result", summary, step));
        }
        return steps;
    }

    private Emitted result(ResultEvent result) {
        long in;
        long out;
        if (!result.modelUsage().isEmpty()) {
            in = result.modelUsage().values().stream()
                    .mapToLong(u -> (long) u.inputTokens() + u.cacheReadInputTokens() + u.cacheCreationInputTokens())
                    .sum();
            out = result.modelUsage().values().stream()
                    .mapToLong(ResultEvent.ModelUsage::outputTokens)
                    .sum();
        } else {
            ResultEvent.Usage usage = result.usage();
            in = (long) usage.inputTokens() + usage.cacheCreationInputTokens() + usage.cacheReadInputTokens();
            out = usage.outputTokens();
        }
        double cost = Math.max(0, result.totalCostUsd());
        int turns = Math.max(0, result.numTurns());
        TraceStep step = TraceStep.of(turns, Kind.RESULT)
                .withTarget(TraceText.clean(result.subtype(), LABEL_MAX), Optional.empty())
                .withUsage(Math.max(0, in), Math.max(0, out), OptionalDouble.of(cost), false);
        String summary =
                String.format(Locale.ROOT, "%s, %d turns, $%.4f", step.target().orElse("result"), turns, cost);
        return new Emitted("result", summary, step);
    }

    private static String text(JsonNode input, String field) {
        JsonNode value = input.path(field);
        return value.isString() ? value.asString("") : "";
    }

    /** A tool name from the model, cut to a safe token. */
    public static String name(String raw) {
        String cleaned = UNSAFE_NAME.matcher(raw).replaceAll("_");
        return cleaned.length() > TOOL_MAX ? cleaned.substring(0, TOOL_MAX) : cleaned;
    }

    private static String id(String raw) {
        String cleaned = UNSAFE_ID.matcher(raw).replaceAll("_");
        return cleaned.length() > TOOL_USE_ID_MAX ? cleaned.substring(0, TOOL_USE_ID_MAX) : cleaned;
    }

    private static Optional<String> findingId(String raw) {
        String cleaned = UNSAFE_NAME.matcher(raw.strip()).replaceAll("_");
        String cut = cleaned.length() > FINDING_ID_MAX ? cleaned.substring(0, FINDING_ID_MAX) : cleaned;
        return cut.isEmpty() ? Optional.empty() : Optional.of(cut);
    }
}
