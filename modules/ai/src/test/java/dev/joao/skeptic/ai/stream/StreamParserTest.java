package dev.joao.skeptic.ai.stream;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Test parsing of real stream-json traces. */
class StreamParserTest {

    record Scenario(
            String file,
            String scenario,
            String expectedSubtype,
            String expectedTerminalReason,
            int expectedTurns,
            int expectedDenialsCount,
            List<String> startupAssertions,
            List<String> capturedTools,
            List<String> mcpTools) {}

    private static List<String> strings(JsonNode array) {
        return java.util.stream.StreamSupport.stream(array.spliterator(), false)
                .map(JsonNode::asString)
                .toList();
    }

    static List<Scenario> scenarios() throws IOException {
        Path manifestPath = fixtureDir().resolve("manifest.json");
        ObjectMapper mapper = new ObjectMapper();
        JsonNode manifest = mapper.readTree(manifestPath.toFile());

        return java.util.stream.StreamSupport.stream(manifest.spliterator(), false)
                .map(node -> new Scenario(
                        node.path("file").asString(""),
                        node.path("scenario").asString(""),
                        node.path("expectedSubtype").asString(""),
                        node.path("expectedTerminalReason").asString(""),
                        node.path("expectedTurns").asInt(0),
                        node.path("expectedDenialsCount").asInt(0),
                        java.util.stream.StreamSupport.stream(
                                        node.path("startupAssertions").spliterator(), false)
                                .map(JsonNode::asString)
                                .toList(),
                        strings(node.path("capturedTools")),
                        strings(node.path("mcpTools"))))
                .toList();
    }

    @ParameterizedTest
    @MethodSource("scenarios")
    void parseFixtures(Scenario scenario) throws Exception {
        Path fixture = fixtureDir().resolve(scenario.file());
        StreamParser parser = StreamParsers.create();

        List<StreamEvent> events = parser.parse(fixture).toList();

        assertFalse(events.isEmpty(), "Should parse at least one event");

        // Find system/init
        SystemInitEvent init = events.stream()
                .filter(e -> e instanceof SystemInitEvent)
                .map(e -> (SystemInitEvent) e)
                .findFirst()
                .orElse(null);
        assertNotNull(init, "Should have system/init event");
        assertTrue(init.offset() >= 0, "Offset should be non-negative");
        assertTrue(init.length() > 0, "Length should be positive");
        assertNotNull(init.sessionId(), "Session ID should be present");

        // The captures ran with these settings (spikes/ai3, and --tools as recorded per capture), so the outcome
        // is the real assertion result
        List<String> codes = StartupAssertions.check(
                        init,
                        new StartupAssertions.Expected(
                                java.util.Optional.of("code-review"),
                                "skeptic",
                                java.util.Optional.of(java.util.Set.copyOf(scenario.mcpTools())),
                                true,
                                java.util.Set.copyOf(scenario.capturedTools()),
                                "claude-haiku-5-5",
                                "dontAsk"))
                .stream()
                .map(StartupAssertions.AssertionFailure::code)
                .sorted()
                .toList();
        assertEquals(
                scenario.startupAssertions().stream().sorted().toList(),
                codes,
                "Start-up assertion codes should match");

        // Find result
        ResultEvent result = events.stream()
                .filter(e -> e instanceof ResultEvent)
                .map(e -> (ResultEvent) e)
                .findFirst()
                .orElse(null);
        assertNotNull(result, "Should have result event");
        assertEquals(scenario.expectedSubtype(), result.subtype(), "Result subtype should match");
        assertEquals(scenario.expectedTerminalReason(), result.terminalReason(), "Terminal reason should match");
        assertEquals(scenario.expectedTurns(), result.numTurns(), "Number of turns should match");
        assertEquals(
                scenario.expectedDenialsCount(), result.permissionDenials().size(), "Number of denials should match");
        result.permissionDenials().forEach(d -> {
            assertFalse(d.toolName().isEmpty(), "Denied tool name should be parsed");
            assertFalse(d.toolUseId().isEmpty(), "Denied tool use id should be parsed");
        });
        assertTrue(result.totalCostUsd() >= 0, "Cost should be non-negative");
        assertNotNull(result.permissionDenials(), "Permission denials should be present");
    }

    @Test
    void theConnectedCaptureHasAnMcpToolCallAndItsResult() throws Exception {
        // 2a A4: real output of claude 2.1.322 against APP-5's /mcp. The status string is "connected", tools are
        // named mcp__skeptic__<tool>, and the call's result comes back as a tool_result for the same id
        List<StreamEvent> events = StreamParsers.create()
                .parse(fixtureDir().resolve("mcp-connected.jsonl"))
                .toList();
        assertTrue(events.stream().noneMatch(e -> e instanceof ParseProblemEvent));
        SystemInitEvent init = (SystemInitEvent) events.getFirst();
        assertEquals(List.of(new SystemInitEvent.McpServer("skeptic", "connected", "dynamic")), init.mcpServers());
        AssistantMessageEvent.ToolUseBlock call = events.stream()
                .filter(e -> e instanceof AssistantMessageEvent)
                .flatMap(e -> ((AssistantMessageEvent) e).content().stream())
                .filter(b -> b instanceof AssistantMessageEvent.ToolUseBlock)
                .map(b -> (AssistantMessageEvent.ToolUseBlock) b)
                .findFirst()
                .orElseThrow();
        assertEquals("mcp__skeptic__github_pr", call.name());
        UserMessageEvent.ToolResultBlock result = events.stream()
                .filter(e -> e instanceof UserMessageEvent)
                .flatMap(e -> ((UserMessageEvent) e).content().stream())
                .findFirst()
                .orElseThrow();
        assertEquals(call.id(), result.toolUseId());
        assertTrue(result.content().contains("\"number\":1"), result.content());
        assertFalse(result.isError());
    }

    @Test
    void allFixturesInManifest() throws Exception {
        List<String> manifestFiles = scenarios().stream().map(Scenario::file).toList();
        List<String> actualFiles = Files.list(fixtureDir())
                .filter(p -> p.getFileName().toString().endsWith(".jsonl"))
                .map(p -> p.getFileName().toString())
                .sorted()
                .toList();

        for (String actual : actualFiles) {
            assertTrue(manifestFiles.contains(actual), "Fixture " + actual + " not in manifest");
        }
    }

    @Test
    void truncatedLastLineEmitsProblem() throws Exception {
        String input = "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"test-123\"}\n"
                + "{\"type\":\"result\",\"subtype\":\"success";
        // No newline at end

        StreamParser parser = StreamParsers.create();
        List<StreamEvent> events = parser.parse(stringToStream(input)).toList();

        // Should have init event plus a parse problem
        assertTrue(events.size() >= 2, "Should have at least 2 events");
        assertTrue(events.stream().anyMatch(e -> e instanceof SystemInitEvent), "Should have parsed first line");
        assertTrue(events.stream().anyMatch(e -> e instanceof ParseProblemEvent), "Should have parse problem");

        ParseProblemEvent problem = events.stream()
                .filter(e -> e instanceof ParseProblemEvent)
                .map(e -> (ParseProblemEvent) e)
                .findFirst()
                .orElseThrow();

        assertTrue(
                problem.problem().contains("Truncated"),
                "Problem should mention truncation, got: " + problem.problem());
    }

    @Test
    void invalidJsonEmitsProblem() throws Exception {
        String input = "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"test-123\"}\n"
                + "not valid json\n"
                + "{\"type\":\"result\",\"subtype\":\"success\"}";

        StreamParser parser = StreamParsers.create();
        List<StreamEvent> events = parser.parse(stringToStream(input)).toList();

        // Should have init, problem, then possibly result if it continues
        assertTrue(events.stream().anyMatch(e -> e instanceof ParseProblemEvent), "Should have parse problem");

        ParseProblemEvent problem = events.stream()
                .filter(e -> e instanceof ParseProblemEvent)
                .map(e -> (ParseProblemEvent) e)
                .findFirst()
                .orElseThrow();

        assertTrue(problem.problem().contains("Invalid JSON"), "Problem should mention invalid JSON");
        assertTrue(problem.line().isPresent(), "Problem should have line");
        assertTrue(problem.cause().isPresent(), "Problem should have cause");
    }

    @Test
    void unknownEventTypeKeptAsUnknown() throws Exception {
        // Add newline to avoid truncation detection
        String input = "{\"type\":\"future_event\",\"subtype\":\"new_feature\",\"data\":\"xyz\"}\n";

        StreamParser parser = StreamParsers.create();
        List<StreamEvent> events = parser.parse(stringToStream(input)).toList();

        assertEquals(1, events.size(), "Should have one event");
        assertTrue(events.get(0) instanceof UnknownEvent, "Should be UnknownEvent");

        UnknownEvent unknown = (UnknownEvent) events.get(0);
        assertEquals("future_event", unknown.type(), "Type should be preserved");
        assertEquals(java.util.Optional.of("new_feature"), unknown.subtype(), "Subtype should be preserved");
        assertNotNull(unknown.rawJson(), "Raw JSON should be present");
    }

    @Test
    void byteOffsetsCorrectForMultibyteUtf8() throws Exception {
        // UTF-8 character "€" is 3 bytes: E2 82 AC
        String line1 = "{\"type\":\"system\",\"text\":\"€\"}\n"; // Contains €
        String line2 = "{\"type\":\"result\"}\n";

        byte[] bytes = (line1 + line2).getBytes(StandardCharsets.UTF_8);
        int line1Bytes = line1.getBytes(StandardCharsets.UTF_8).length;

        StreamParser parser = StreamParsers.create();
        List<StreamEvent> events = parser.parse(new ByteArrayInputStream(bytes)).toList();

        assertEquals(2, events.size(), "Should have 2 events");

        StreamEvent first = events.get(0);
        StreamEvent second = events.get(1);

        assertEquals(0, first.offset(), "First event should start at 0");
        assertEquals(line1Bytes, first.length(), "First event length should match byte length");
        assertEquals(line1Bytes, second.offset(), "Second event should start after first");

        // Verify we can slice the original bytes correctly
        byte[] slice1 = new byte[first.length()];
        System.arraycopy(bytes, (int) first.offset(), slice1, 0, first.length());
        assertEquals(line1, new String(slice1, StandardCharsets.UTF_8), "Slice should reproduce line");
    }

    private static InputStream stringToStream(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    private static Path fixtureDir() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("fixtures/stream-json");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("fixtures/stream-json not found");
    }
}
