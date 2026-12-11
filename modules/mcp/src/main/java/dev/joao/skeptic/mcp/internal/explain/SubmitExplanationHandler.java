package dev.joao.skeptic.mcp.internal.explain;

import dev.joao.skeptic.mcp.explain.ExplainScope;
import dev.joao.skeptic.mcp.explain.ExplainSink;
import dev.joao.skeptic.mcp.explain.Explanation;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The handler of {@code submit_explanation} (AI-9). Bound to one {@link ExplainScope} when its registry is built: the
 * {@code ReviewScope} the registry passes is ignored, and no argument names a PR or commit (the schema forbids extra
 * properties). The arguments' shape and bounds were checked against the contract's schema and {@code validation}
 * block before this runs.
 *
 * <p>Keys are checked against the scope: a summary of a story the scope does not hold, a note on a symbol that is not
 * in its story's tree, and a repeat of a story or of a symbol within its story are dropped and counted, with the
 * agent's key quoted in the reason. Text is cleaned of control and format characters. A submission that keeps no
 * story is rejected, so the agent can fix its keys. Only what is kept reaches the {@link ExplainSink}, the one thing
 * this handler writes to.
 */
public final class SubmitExplanationHandler {
    private SubmitExplanationHandler() {}

    public static ToolHandler of(ExplainScope scope, ExplainSink sink, ObjectMapper mapper) {
        return (ignored, args) -> submit(scope, sink, mapper, args);
    }

    private static ToolResult submit(ExplainScope scope, ExplainSink sink, ObjectMapper mapper, JsonNode args) {
        Map<String, Explanation.Story> kept = new LinkedHashMap<>();
        List<String> reasons = new ArrayList<>();
        int dropped = 0;
        for (JsonNode entry : args.path("stories")) {
            String story = entry.path("story").asString();
            JsonNode notes = entry.path("stageNotes");
            if (!scope.stories().containsKey(story)) {
                dropped += 1 + notes.size();
                reasons.add("story " + Quoted.of(story) + " is not in context/stories.md: its summary and "
                        + notes.size() + " note(s) dropped");
                continue;
            }
            if (kept.containsKey(story)) {
                dropped += 1 + notes.size();
                reasons.add("story " + story + " came twice: the repeat and its " + notes.size() + " note(s) dropped");
                continue;
            }
            Set<String> symbols = scope.stories().get(story);
            Set<String> seen = new HashSet<>();
            List<Explanation.StageNote> stageNotes = new ArrayList<>();
            for (JsonNode note : notes) {
                String symbol = note.path("symbol").asString();
                if (!symbols.contains(symbol)) {
                    dropped++;
                    reasons.add(
                            "symbol " + Quoted.of(symbol) + " is not in story " + story + "'s tree: its note dropped");
                } else if (!seen.add(symbol)) {
                    dropped++;
                    reasons.add(
                            "symbol " + Quoted.of(symbol) + " came twice in story " + story + ": the repeat dropped");
                } else {
                    stageNotes.add(new Explanation.StageNote(
                            symbol, clean(note.path("note").asString())));
                }
            }
            kept.put(
                    story,
                    new Explanation.Story(story, clean(entry.path("flowSummary").asString()), stageNotes));
        }
        if (kept.isEmpty()) {
            List<String> errors = new ArrayList<>();
            errors.add("No story could be kept. Key each summary by a story id of context/stories.md and each note"
                    + " by a symbol id of that story's tree");
            errors.addAll(reasons.subList(0, Math.min(reasons.size(), Explanation.MAX_REASONS)));
            return rejected(mapper, errors);
        }
        Explanation explanation = new Explanation(List.copyOf(kept.values()), dropped, reasons);
        if (!sink.submit(scope, explanation)) {
            return rejected(mapper, List.of("This explanation has ended: nothing more is kept"));
        }
        ObjectNode out = mapper.createObjectNode();
        out.put("status", "accepted");
        out.put("stories", explanation.stories().size());
        out.put("notes", explanation.notes());
        out.put("dropped", explanation.dropped());
        ArrayNode why = out.putArray("droppedReasons");
        explanation.droppedReasons().forEach(why::add);
        return ToolResult.success(out);
    }

    private static ToolResult rejected(ObjectMapper mapper, List<String> errors) {
        ObjectNode out = mapper.createObjectNode();
        out.put("status", "rejected");
        ArrayNode list = out.putArray("errors");
        errors.forEach(list::add);
        return ToolResult.success(out);
    }

    /**
     * The model's text without control characters but line breaks, format characters (bidi overrides, zero-width
     * marks), separators or lone surrogates, stripped. Shown as text: its Markdown or HTML stays inert.
     */
    static String clean(String text) {
        String normalised = text.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder out = new StringBuilder(normalised.length());
        normalised.codePoints().forEach(cp -> {
            if (cp == '\n') {
                out.append('\n');
                return;
            }
            int type = Character.getType(cp);
            if (type == Character.CONTROL
                    || type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR
                    || type == Character.SURROGATE
                    || type == Character.PRIVATE_USE
                    || type == Character.UNASSIGNED) {
                return;
            }
            out.appendCodePoint(cp);
        });
        return out.toString().strip();
    }
}
