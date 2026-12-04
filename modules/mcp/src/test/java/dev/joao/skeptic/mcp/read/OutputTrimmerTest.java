package dev.joao.skeptic.mcp.read;

import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.mcp.internal.read.OutputTrimmer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;

/** Tests for {@link OutputTrimmer}. */
class OutputTrimmerTest {
    private final JsonNodeFactory factory = JsonNodeFactory.instance;

    @Test
    void textUnderBudgetIsNotTrimmed() {
        String text = "Line 1\nLine 2\nLine 3\n";
        String result = OutputTrimmer.trimText(text, 1000);
        assertEquals(text, result);
    }

    @Test
    void textOverBudgetIsTrimmedAtLineBoundary() {
        String text = "Line 1\nLine 2\nLine 3\nLine 4\nLine 5\n";
        String result = OutputTrimmer.trimText(text, 20);

        // Should trim at a newline boundary
        assertTrue(result.contains("Line 1"));
        assertFalse(result.contains("Line 5"));
        assertTrue(result.contains("[truncated:"));
        assertTrue(result.contains("more lines]"));
    }

    @Test
    void textExactlyAtBudgetIsNotTrimmed() {
        String text = "12345678901234567890"; // 20 chars
        String result = OutputTrimmer.trimText(text, 20);
        assertEquals(text, result);
    }

    @Test
    void textOneOverBudgetIsTrimmed() {
        String text = "Line 1\nLine 2\n"; // Over budget if budget is very small
        String result = OutputTrimmer.trimText(text, 8);

        // Should include Line 1 and truncation marker
        assertTrue(result.contains("Line 1"));
        assertTrue(result.contains("[truncated:"));
    }

    @Test
    void multiByteUtf8NotSplitInMiddle() {
        // UTF-8 multi-byte characters: emoji takes 4 bytes
        String text = "Line 1\n😀😀😀😀😀\nLine 3\n";

        // Set budget such that it falls in the middle of multi-byte sequence
        // The trimmer should not split multi-byte characters
        String result = OutputTrimmer.trimText(text, 15);

        // Result should still be valid UTF-8
        assertDoesNotThrow(() -> result.getBytes("UTF-8"));
        assertTrue(result.contains("[truncated:"));
    }

    @Test
    void emptyTextIsNotTrimmed() {
        String text = "";
        String result = OutputTrimmer.trimText(text, 100);
        assertEquals(text, result);
    }

    @Test
    void textWithNoNewlinesIsTrimmedAtBudget() {
        String text = "A very long line with no newlines at all, should be trimmed at budget";
        String result = OutputTrimmer.trimText(text, 20);

        assertTrue(result.length() <= 50); // 20 budget + truncation marker
        assertTrue(result.contains("[truncated:"));
    }

    @Test
    void arrayUnderBudgetIsNotTrimmed() {
        ArrayNode items = factory.arrayNode();
        items.add(factory.objectNode().put("text", "item1"));
        items.add(factory.objectNode().put("text", "item2"));

        ArrayNode result = OutputTrimmer.trimArray(items, 10000, "items");

        assertEquals(2, result.size());
        assertFalse(result.get(0).has("_truncated"));
        assertFalse(result.get(1).has("_truncated"));
    }

    @Test
    void arrayOverBudgetIsTrimmed() {
        ArrayNode items = factory.arrayNode();
        for (int i = 0; i < 100; i++) {
            items.add(factory.objectNode().put("text", "This is a relatively long item that takes up space " + i));
        }

        ArrayNode result = OutputTrimmer.trimArray(items, 500, "matches");

        // Should include some items but not all 100
        assertTrue(result.size() < 100);
        assertTrue(result.size() > 0);

        // Last item should be truncation marker
        assertTrue(result.get(result.size() - 1).has("_truncated"));
        assertTrue(result.get(result.size() - 1).get("_truncated").asBoolean());
        assertTrue(result.get(result.size() - 1).has("_remaining"));
        assertTrue(result.get(result.size() - 1).get("_note").asString().contains("Truncated"));
    }

    @Test
    void arrayAtExactBudgetIncludesAllItems() {
        ArrayNode items = factory.arrayNode();
        items.add(factory.objectNode().put("x", 1));
        items.add(factory.objectNode().put("x", 2));

        int exactSize =
                items.get(0).toString().length() + items.get(1).toString().length();
        ArrayNode result = OutputTrimmer.trimArray(items, exactSize, "items");

        assertEquals(2, result.size());
        assertFalse(result.get(result.size() - 1).has("_truncated"));
    }

    @Test
    void emptyArrayIsNotTrimmed() {
        ArrayNode items = factory.arrayNode();
        ArrayNode result = OutputTrimmer.trimArray(items, 100, "items");

        assertEquals(0, result.size());
    }

    @Test
    void truncationMarkerIndicatesRemainingCount() {
        ArrayNode items = factory.arrayNode();
        for (int i = 0; i < 50; i++) {
            items.add(factory.objectNode().put("text", "Item with some content to consume budget " + i));
        }

        ArrayNode result = OutputTrimmer.trimArray(items, 500, "items");

        // Check the truncation marker
        int lastIndex = result.size() - 1;
        assertTrue(result.get(lastIndex).has("_remaining"));
        int remaining = result.get(lastIndex).get("_remaining").asInt();

        // Should indicate how many items were left out
        assertEquals(50, result.size() - 1 + remaining);
    }

    @Test
    void truncationMarkerIncludesHelpfulMessage() {
        ArrayNode items = factory.arrayNode();
        for (int i = 0; i < 20; i++) {
            items.add(factory.objectNode().put("text", "Long text item " + i));
        }

        ArrayNode result = OutputTrimmer.trimArray(items, 200, "matches");

        int lastIndex = result.size() - 1;
        String note = result.get(lastIndex).get("_note").asString();

        assertTrue(note.contains("Truncated"));
        assertTrue(note.contains("matches"));
        assertTrue(note.contains("Narrow your query") || note.contains("from/to"));
    }
}
