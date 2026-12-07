package dev.joao.skeptic.mcp.internal.read;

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
 * The size budget the registry applies to every tool's successful output (DESIGN §8.1). Lines longer than
 * {@code maxLineChars} code points are cut with a marker, then trailing array items are dropped and long strings
 * cut at a line boundary until the serialised output fits {@code maxBytes}. Required fields are never removed, so
 * the output still meets its schema. A trimmed output gets a top-level {@code _trimmed} note, and its
 * {@code truncated} flag, when the tool has one, is set.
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
            if (spot.isEmpty()) {
                break;
            }
            shrink(spot.get(), size - limit, stats);
            int next = size(copy);
            if (next >= size) {
                break;
            }
            size = next;
        }
        if (stats.items > 0 || stats.lines > 0 || stats.strings > 0) {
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

    private static Optional<Spot> largest(ObjectNode root) {
        List<Spot> spots = new ArrayList<>();
        collect(root, spots);
        Optional<Spot> best = spots.stream()
                .filter(s -> !(s.node instanceof ArrayNode a) || a.size() > 1)
                .max((a, b) -> Integer.compare(a.bytes, b.bytes));
        if (best.isPresent()) {
            return best;
        }
        // Only single-item arrays are left: drop the item
        return spots.stream().max((a, b) -> Integer.compare(a.bytes, b.bytes));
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

    private static final class Stats {
        int items;
        int lines;
        int strings;
    }
}
