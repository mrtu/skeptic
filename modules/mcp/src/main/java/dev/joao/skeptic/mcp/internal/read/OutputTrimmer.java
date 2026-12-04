package dev.joao.skeptic.mcp.internal.read;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Trims tool output to fit size budgets, cutting at line or item boundaries.
 * Adds markers indicating what was cut and how to request more.
 */
public final class OutputTrimmer {
    private static final int DEFAULT_BUDGET_BYTES = 50_000; // ~50KB
    private static final JsonNodeFactory factory = JsonNodeFactory.instance;

    private OutputTrimmer() {}

    /**
     * Trims an array of items (e.g., grep matches, log lines) to fit the budget.
     *
     * @param items the array to trim
     * @param budget maximum size in approximate bytes
     * @param itemType description of what's being trimmed (e.g., "matches", "lines")
     * @return trimmed array with truncation marker if needed
     */
    public static ArrayNode trimArray(ArrayNode items, int budget, String itemType) {
        ArrayNode result = factory.arrayNode();
        int size = 0;
        int included = 0;

        for (JsonNode item : items) {
            int itemSize = estimateSize(item);
            if (size + itemSize > budget && included > 0) {
                // Add truncation marker
                result.add(createTruncationMarker(items.size() - included, itemType));
                return result;
            }
            result.add(item);
            size += itemSize;
            included++;
        }

        return result;
    }

    /**
     * Trims text content at line boundaries.
     *
     * @param text the text to trim
     * @param budget maximum size in bytes
     * @return trimmed text with marker if truncated
     */
    public static String trimText(String text, int budget) {
        if (text.length() <= budget) {
            return text;
        }

        // Find the last newline before the budget
        int lastNewline = text.lastIndexOf('\n', budget);
        if (lastNewline < 0) {
            lastNewline = budget;
        }

        int linesRemaining = countLines(text.substring(lastNewline));
        return text.substring(0, lastNewline) + "\n... [truncated: " + linesRemaining + " more lines]";
    }

    /**
     * Creates a truncation marker object.
     */
    private static ObjectNode createTruncationMarker(int remaining, String itemType) {
        ObjectNode marker = factory.objectNode();
        marker.put("_truncated", true);
        marker.put("_remaining", remaining);
        marker.put(
                "_note",
                "Truncated: " + remaining + " more " + itemType
                        + " available. Narrow your query or use from/to range.");
        return marker;
    }

    /**
     * Estimates the size of a JSON node in bytes.
     */
    private static int estimateSize(JsonNode node) {
        return node.toString().length();
    }

    /**
     * Counts newlines in a string.
     */
    private static int countLines(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }

    public static int defaultBudget() {
        return DEFAULT_BUDGET_BYTES;
    }
}
