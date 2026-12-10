package dev.joao.skeptic.workflows.internal.trace;

import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.ai.stream.StreamParsers;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Stream-json for the trace tests: recorded fixtures, and lines built from maps. */
public final class Streams {

    static final JsonMapper JSON = JsonMapper.builder().build();
    public static final String RUN = "/runs/01JOB/repo";

    private Streams() {}

    /** The repository's {@code fixtures/<sub>} directory. */
    public static Path fixtures(String sub) {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("fixtures").resolve(sub);
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("fixtures/" + sub + " not found");
    }

    /** Parses stream-json lines with the {@code ai} parser. */
    public static List<StreamEvent> parse(List<String> lines) {
        String joined = String.join("\n", lines) + "\n";
        try (var events =
                StreamParsers.create().parse(new ByteArrayInputStream(joined.getBytes(StandardCharsets.UTF_8)))) {
            return new ArrayList<>(events.toList());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static List<StreamEvent> parse(Path file) {
        try (var events = StreamParsers.create().parse(file)) {
            return new ArrayList<>(events.toList());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String init(String cwd, String model) {
        return line(Map.of(
                "type",
                "system",
                "subtype",
                "init",
                "session_id",
                "s-1",
                "cwd",
                cwd,
                "model",
                model,
                "tools",
                List.of(),
                "mcp_servers",
                List.of(),
                "skills",
                List.of()));
    }

    /** An assistant message with one tool call and the given usage. */
    public static String toolUse(String messageId, String id, String name, Map<String, Object> input) {
        return assistant(
                messageId,
                List.of(Map.of("type", "tool_use", "id", id, "name", name, "input", input)),
                Map.of("input_tokens", 10, "output_tokens", 5));
    }

    public static String text(String messageId, String text) {
        return assistant(
                messageId,
                List.of(Map.of("type", "text", "text", text)),
                Map.of("input_tokens", 10, "output_tokens", 5));
    }

    public static String assistant(String messageId, List<Map<String, Object>> content, Map<String, Object> usage) {
        return line(Map.of(
                "type",
                "assistant",
                "message",
                Map.of(
                        "id", messageId,
                        "model", "claude-haiku-5-5",
                        "role", "assistant",
                        "content", content,
                        "usage", usage)));
    }

    public static String toolResult(String id, boolean error) {
        return line(Map.of(
                "type",
                "user",
                "message",
                Map.of(
                        "role",
                        "user",
                        "content",
                        List.of(Map.of(
                                "type", "tool_result", "tool_use_id", id, "content", "output", "is_error", error)))));
    }

    public static String denied(String id) {
        return line(Map.of("type", "system", "subtype", "permission_denied", "tool_name", "Bash", "tool_use_id", id));
    }

    public static String result(int turns, double cost) {
        ObjectNode result = JSON.createObjectNode();
        result.put("type", "result");
        result.put("subtype", "success");
        result.put("num_turns", turns);
        result.put("total_cost_usd", cost);
        result.putObject("usage").put("input_tokens", 100).put("output_tokens", 50);
        return JSON.writeValueAsString(result);
    }

    public static String line(Map<String, Object> value) {
        return JSON.writeValueAsString(value);
    }
}
