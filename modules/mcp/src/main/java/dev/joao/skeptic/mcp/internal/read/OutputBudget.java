package dev.joao.skeptic.mcp.internal.read;

import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * The size budget the registry applies to every tool's output, successes and errors alike (DESIGN §8.1). Lines
 * longer than {@code maxLineChars} code points are cut with a marker, then trailing array items are dropped and long
 * strings cut at a line boundary until the serialised output fits {@code maxBytes}. When neither is left to shrink, a
 * nested object that is still too big, such as a lone array item or a large object outside any array, becomes a
 * stub: its first fields stay while they take at most {@value #STUB_KEEP_BYTES} bytes (an item's {@code id} and
 * {@code title}), with arrays and objects emptied and long strings cut, and a {@value #STUB_MARKER} field says so (wave 3 review, F3-3 and F3-4). Required fields are never
 * removed, so the output still meets its schema. A trimmed output gets a top-level {@code _trimmed} note, and its
 * {@code truncated} flag, when the tool has one, is set. An error's message and details are cut to the budget by
 * {@link #fit(ToolResult.ToolError)}, since they can echo the agent's own input.
 *
 * @param maxBytes largest serialised output in UTF-8 bytes, at least {@link #MIN_BYTES}
 * @param maxLineChars longest line kept whole, in code points, at least {@link #MIN_LINE_CHARS}
 */
public record OutputBudget(int maxBytes, int maxLineChars) {
    public static final int MIN_BYTES = 4096;
    public static final int MIN_LINE_CHARS = 80;
    public static final int DEFAULT_BYTES = 64 * 1024;
    public static final int DEFAULT_LINE_CHARS = 2000;
    public static final OutputBudget DEFAULT = new OutputBudget(DEFAULT_BYTES, DEFAULT_LINE_CHARS);

    /** Room left for the {@code _trimmed} note. */
    static final int NOTE_RESERVE = 400;

    /** Strings shorter than this are never cut to meet the byte budget. */
    static final int MIN_CUT_CHARS = 256;

    /** Objects smaller than this are never made stubs. */
    static final int MIN_STUB_BYTES = 512;

    /** How much of an object's first fields a stub keeps. */
    static final int STUB_KEEP_BYTES = 1024;

    /** The field a stub gets, saying what was left out. */
    public static final String STUB_MARKER = "_cut";

    private static final ObjectMapper JSON = new ObjectMapper();

    public OutputBudget {
        if (maxBytes < MIN_BYTES) {
            throw new IllegalArgumentException("maxBytes must be at least " + MIN_BYTES);
        }
        if (maxLineChars < MIN_LINE_CHARS) {
            throw new IllegalArgumentException("maxLineChars must be at least " + MIN_LINE_CHARS);
        }
    }

    /** The output fitted to the budget. The argument is not changed. Only objects are trimmed. */
    public JsonNode fit(JsonNode output) {
        if (!(output instanceof ObjectNode original)) {
            return output;
        }
        ObjectNode copy = original.deepCopy();
        Stats stats = new Stats();
        cutLongLines(copy, stats);
        int limit = maxBytes - NOTE_RESERVE;
        int size = size(copy);
        while (size > limit) {
            Optional<Spot> spot = largest(copy);
            if (spot.isPresent()) {
                shrink(spot.get(), size - limit, stats);
            } else {
                Optional<Spot> object = stubCandidate(copy, size - limit);
                if (object.isEmpty()) {
                    break;
                }
                stub(object.get(), stats);
            }
            int next = size(copy);
            if (next >= size) {
                break;
            }
            size = next;
        }
        if (stats.items > 0 || stats.lines > 0 || stats.strings > 0 || stats.stubs > 0) {
            if (copy.path("truncated").isBoolean()) {
                copy.put("truncated", true);
            }
            copy.put("_trimmed", note(stats));
        }
        return copy;
    }

    private String note(Stats stats) {
        List<String> parts = new ArrayList<>();
        if (stats.lines > 0) {
            parts.add(stats.lines + (stats.lines == 1 ? " line" : " lines") + " over " + maxLineChars
                    + " characters cut");
        }
        if (stats.items > 0) {
            parts.add(stats.items + (stats.items == 1 ? " item" : " items") + " dropped from the end");
        }
        if (stats.strings > 0) {
            parts.add(stats.strings + (stats.strings == 1 ? " text" : " texts") + " cut short");
        }
        if (stats.stubs > 0) {
            parts.add(stats.stubs + (stats.stubs == 1 ? " object" : " objects") + " too large shown as a stub with "
                    + STUB_MARKER);
        }
        return "Output trimmed to the " + maxBytes + " byte budget: " + String.join(", ", parts)
                + ". Narrow the request (from and to, pathGlob, kind) to see the rest.";
    }

    private void cutLongLines(JsonNode node, Stats stats) {
        if (node instanceof ObjectNode object) {
            for (Map.Entry<String, JsonNode> e : new ArrayList<>(object.properties())) {
                if (e.getValue().isString()) {
                    object.put(e.getKey(), cutLines(e.getValue().stringValue(), stats));
                } else {
                    cutLongLines(e.getValue(), stats);
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                if (array.get(i).isString()) {
                    array.set(i, StringNode.valueOf(cutLines(array.get(i).stringValue(), stats)));
                } else {
                    cutLongLines(array.get(i), stats);
                }
            }
        }
    }

    private String cutLines(String text, Stats stats) {
        if (text.length() <= maxLineChars) {
            return text;
        }
        String[] lines = text.split("\n", -1);
        boolean changed = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int points = line.codePointCount(0, line.length());
            if (points > maxLineChars) {
                lines[i] = line.substring(0, line.offsetByCodePoints(0, maxLineChars)) + " … [line cut: "
                        + (points - maxLineChars) + " more characters]";
                stats.lines++;
                changed = true;
            }
        }
        return changed ? String.join("\n", lines) : text;
    }

    /** Where a shrinkable node sits: a container and a key or index. */
    private record Spot(JsonNode parent, String key, int index, JsonNode node, int bytes) {}

    /** The largest array of several items or long string, or empty when only lone items and objects are left. */
    private static Optional<Spot> largest(ObjectNode root) {
        List<Spot> spots = new ArrayList<>();
        collect(root, spots);
        return spots.stream()
                .filter(s -> !(s.node instanceof ArrayNode a) || a.size() > 1)
                .max((a, b) -> Integer.compare(a.bytes, b.bytes));
    }

    /**
     * The object to make a stub of, or a lone array item that is not an object to drop: the smallest one whose
     * removal covers {@code excess}, so the stub is as deep as it can be (a fact's payload before the fact), else
     * the largest. The root and objects already stubs are never chosen.
     */
    private static Optional<Spot> stubCandidate(ObjectNode root, int excess) {
        List<Spot> spots = new ArrayList<>();
        collectObjects(root, spots);
        Optional<Spot> enough =
                spots.stream().filter(s -> s.bytes >= excess).min((a, b) -> Integer.compare(a.bytes, b.bytes));
        return enough.isPresent() ? enough : spots.stream().max((a, b) -> Integer.compare(a.bytes, b.bytes));
    }

    private static void collectObjects(JsonNode node, List<Spot> spots) {
        if (node instanceof ObjectNode object) {
            for (Map.Entry<String, JsonNode> e : object.properties()) {
                considerObject(node, e.getKey(), -1, e.getValue(), spots);
            }
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                considerObject(node, "", i, array.get(i), spots);
            }
        }
    }

    private static void considerObject(JsonNode parent, String key, int index, JsonNode child, List<Spot> spots) {
        if (child instanceof ObjectNode object && !object.has(STUB_MARKER)) {
            int bytes = size(child);
            if (bytes >= MIN_STUB_BYTES) {
                spots.add(new Spot(parent, key, index, child, bytes));
            }
        } else if (!child.isContainer() && parent instanceof ArrayNode lone && lone.size() == 1) {
            // a lone scalar item too large to cut: dropped as before
            spots.add(new Spot(parent, key, index, child, size(child)));
        }
        collectObjects(child, spots);
    }

    /** Makes the object a stub in place, or drops a lone scalar item. */
    private static void stub(Spot spot, Stats stats) {
        if (!(spot.node instanceof ObjectNode object)) {
            ((ArrayNode) spot.parent).remove(spot.index);
            stats.items++;
            return;
        }
        int bytes = spot.bytes;
        List<Map.Entry<String, JsonNode>> fields = new ArrayList<>(object.properties());
        object.removeAll();
        int kept = 0;
        for (Map.Entry<String, JsonNode> e : fields) {
            JsonNode value = e.getValue();
            JsonNode brief = value instanceof ArrayNode
                    ? JSON.createArrayNode()
                    : value instanceof ObjectNode
                            ? JSON.createObjectNode()
                            : value.isString() && value.stringValue().length() > MIN_CUT_CHARS
                                    ? StringNode.valueOf(cutText(value.stringValue(), MIN_CUT_CHARS))
                                    : value;
            int cost = size(brief) + e.getKey().length() + 4;
            if (kept + cost > STUB_KEEP_BYTES) {
                // the first fields stay, as many as fit: an item's id, kind and title come first
                break;
            }
            object.set(e.getKey(), brief);
            kept += cost;
        }
        object.put(
                STUB_MARKER,
                "This object took " + bytes + " bytes, more than the output budget allows, so only its short fields"
                        + " are shown. Narrow the request to see it");
        stats.stubs++;
    }

    private static void collect(JsonNode node, List<Spot> spots) {
        if (node instanceof ObjectNode object) {
            for (Map.Entry<String, JsonNode> e : object.properties()) {
                consider(node, e.getKey(), -1, e.getValue(), spots);
            }
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                consider(node, "", i, array.get(i), spots);
            }
        }
    }

    private static void consider(JsonNode parent, String key, int index, JsonNode child, List<Spot> spots) {
        if (child instanceof ArrayNode array && !array.isEmpty()) {
            spots.add(new Spot(parent, key, index, child, size(child)));
        } else if (child.isString() && child.stringValue().length() >= MIN_CUT_CHARS) {
            spots.add(new Spot(parent, key, index, child, size(child)));
        }
        collect(child, spots);
    }

    private static void shrink(Spot spot, int excess, Stats stats) {
        if (spot.node instanceof ArrayNode array) {
            int removed = 0;
            while (!array.isEmpty() && removed < excess) {
                removed += size(array.get(array.size() - 1)) + 1;
                array.remove(array.size() - 1);
                stats.items++;
            }
            return;
        }
        String text = spot.node.stringValue();
        String cut = cutText(text, spot.bytes - excess);
        stats.strings++;
        if (spot.parent instanceof ObjectNode object) {
            object.put(spot.key, cut);
        } else if (spot.parent instanceof ArrayNode array) {
            array.set(spot.index, StringNode.valueOf(cut));
        }
    }

    /**
     * The text cut so its JSON form takes about {@code keepBytes}, at a line boundary when one is in the second half
     * of what is kept, with a marker saying how many lines or characters were cut.
     */
    static String cutText(String text, int keepBytes) {
        int keep = Math.max(0, keepBytes - 64);
        int end = 0;
        int bytes = 0;
        while (end < text.length()) {
            int cp = text.codePointAt(end);
            int len = jsonBytes(cp);
            if (bytes + len > keep) {
                break;
            }
            bytes += len;
            end += Character.charCount(cp);
        }
        int newline = end == 0 ? -1 : text.lastIndexOf('\n', end - 1);
        if (newline > end / 2) {
            String rest = text.substring(newline + 1);
            long more = rest.chars().filter(c -> c == '\n').count() + (rest.endsWith("\n") ? 0 : 1);
            return text.substring(0, newline) + "\n… [cut: " + more + (more == 1 ? " more line]" : " more lines]");
        }
        String rest = text.substring(end);
        return text.substring(0, end) + "… [cut: " + rest.codePointCount(0, rest.length()) + " more characters]";
    }

    /** Bytes a code point takes inside a JSON string: escapes for quotes, backslashes and control characters. */
    private static int jsonBytes(int cp) {
        if (cp == '"' || cp == '\\' || cp == '\n' || cp == '\t' || cp == '\r' || cp == '\b' || cp == '\f') {
            return 2;
        }
        if (cp < 0x20) {
            return 6;
        }
        return cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
    }

    static int size(JsonNode node) {
        return JSON.writeValueAsBytes(node).length;
    }

    /**
     * The error with its message and details cut so together they fit the budget. Details are cut first, the message
     * keeps at least half the budget. The code is never changed.
     */
    public ToolResult.ToolError fit(ToolResult.ToolError error) {
        int limit = maxBytes - NOTE_RESERVE;
        int fixed = jsonSize(error.code()) + 64;
        String message = error.message();
        int messageMax = error.details().isPresent() ? (limit - fixed) / 2 : limit - fixed;
        if (jsonSize(message) > messageMax) {
            message = cutText(message, messageMax);
        }
        Optional<String> details = error.details();
        int detailsMax = limit - fixed - jsonSize(message);
        if (details.isPresent() && jsonSize(details.get()) > detailsMax) {
            details = Optional.of(cutText(details.get(), detailsMax));
        }
        return message.equals(error.message()) && details.equals(error.details())
                ? error
                : new ToolResult.ToolError(error.code(), message, details);
    }

    private static int jsonSize(String text) {
        return size(StringNode.valueOf(text));
    }

    private static final class Stats {
        int items;
        int lines;
        int strings;
        int stubs;
    }
}
