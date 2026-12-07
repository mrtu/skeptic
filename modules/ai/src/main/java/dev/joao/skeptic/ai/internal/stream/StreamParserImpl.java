package dev.joao.skeptic.ai.internal.stream;

import dev.joao.skeptic.ai.stream.*;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Parses stream-json lines into typed events.
 *
 * <p>Streams over bytes, tracking offsets correctly for multi-byte UTF-8. Never throws on bad
 * input - emits ParseProblemEvent instead.
 */
public final class StreamParserImpl implements StreamParser {
    private final ObjectMapper objectMapper;
    private final int maxLineBytes;

    public StreamParserImpl() {
        this(LineReader.DEFAULT_MAX_LINE_BYTES);
    }

    /** A parser that reports lines longer than {@code maxLineBytes} as problems instead of holding them. */
    public StreamParserImpl(int maxLineBytes) {
        this.objectMapper = new ObjectMapper();
        this.maxLineBytes = maxLineBytes;
    }

    @Override
    public Stream<StreamEvent> parse(Path traceFile) throws IOException {
        return parse(Files.newInputStream(traceFile));
    }

    @Override
    public Stream<StreamEvent> parse(InputStream inputStream) throws IOException {
        // Buffer the stream for efficient reading
        BufferedInputStream buffered = new BufferedInputStream(inputStream);
        Iterator<StreamEvent> iterator = new LineIterator(buffered, objectMapper, maxLineBytes);
        return StreamSupport.stream(
                        Spliterators.spliteratorUnknownSize(iterator, Spliterator.ORDERED | Spliterator.NONNULL), false)
                .onClose(() -> {
                    try {
                        buffered.close();
                    } catch (IOException e) {
                        // Suppress close exception
                    }
                });
    }

    /**
     * Iterator that reads lines from an InputStream, tracking byte offsets.
     *
     * <p>Emits ParseProblemEvent for bad JSON, truncated lines, overlong lines etc. Never throws. Blank lines are
     * skipped in a loop, never by recursion (security review of AI-3, A1).
     */
    private static final class LineIterator implements Iterator<StreamEvent> {
        private final LineReader input;
        private final ObjectMapper objectMapper;
        private final int maxLineBytes;
        private long offset = 0;
        private int lineNumber = 0;
        private @org.jspecify.annotations.Nullable StreamEvent next = null;
        private boolean eof = false;

        LineIterator(InputStream input, ObjectMapper objectMapper, int maxLineBytes) {
            this.input = new LineReader(input, maxLineBytes);
            this.objectMapper = objectMapper;
            this.maxLineBytes = maxLineBytes;
        }

        @Override
        public boolean hasNext() {
            if (next != null) {
                return true;
            }
            if (eof) {
                return false;
            }
            next = readNext();
            return next != null;
        }

        @Override
        public StreamEvent next() {
            if (!hasNext()) {
                throw new java.util.NoSuchElementException();
            }
            @org.jspecify.annotations.Nullable StreamEvent result = next;
            next = null;
            if (result == null) {
                throw new java.util.NoSuchElementException();
            }
            return result;
        }

        private @org.jspecify.annotations.Nullable StreamEvent readNext() {
            while (true) {
                LineReader.Line read;
                try {
                    Optional<LineReader.Line> maybe = input.next();
                    if (maybe.isEmpty()) {
                        eof = true;
                        return null;
                    }
                    read = maybe.get();
                } catch (IOException e) {
                    // IO error reading - emit problem and stop
                    eof = true;
                    return new ParseProblemEvent(offset, 0, "IO error reading stream: " + e.getMessage());
                }

                lineNumber++;
                long lineOffset = offset;
                int lineLength = (int) Math.min(read.length(), Integer.MAX_VALUE);
                offset += read.length();

                if (read.truncated()) {
                    return new ParseProblemEvent(
                            lineOffset,
                            lineLength,
                            "Line " + lineNumber + " is " + read.length() + " bytes, over the limit of " + maxLineBytes,
                            excerpt(read.bytes()));
                }
                if (!read.terminated()) {
                    return new ParseProblemEvent(
                            lineOffset, lineLength, "Truncated last line (no newline at EOF)", excerpt(read.bytes()));
                }

                String line = new String(read.bytes(), StandardCharsets.UTF_8).trim();
                if (line.isEmpty()) {
                    continue;
                }

                JsonNode json;
                try {
                    json = objectMapper.readTree(line);
                } catch (tools.jackson.core.JacksonException e) {
                    return new ParseProblemEvent(
                            lineOffset, lineLength, "Invalid JSON at line " + lineNumber, excerpt(read.bytes()), e);
                }
                // Mapping a valid line to a typed event must not turn into "Invalid JSON" (A6). The mapping only
                // uses lenient accessors, so this is a guard against a future change, not an expected path
                try {
                    return parseEvent(json, lineOffset, lineLength);
                } catch (RuntimeException e) {
                    return new ParseProblemEvent(
                            lineOffset,
                            lineLength,
                            "Unexpected shape at line " + lineNumber + ": " + e.getMessage(),
                            excerpt(read.bytes()),
                            e);
                }
            }
        }
    }

    /** The first {@link #EXCERPT_BYTES} bytes of a line, for a problem report. */
    static String excerpt(byte[] bytes) {
        int n = Math.min(bytes.length, EXCERPT_BYTES);
        return new String(bytes, 0, n, StandardCharsets.UTF_8).trim();
    }

    /** How much of a bad line a {@link ParseProblemEvent} keeps. */
    public static final int EXCERPT_BYTES = 4096;

    private static StreamEvent parseEvent(JsonNode json, long offset, int length) {
        String type = json.path("type").asString("");
        String subtype = json.path("subtype").asString("");

        return switch (type) {
            case "system" -> {
                if ("init".equals(subtype)) {
                    yield parseSystemInit(json, offset, length);
                }
                yield new UnknownEvent(
                        offset,
                        length,
                        json,
                        type,
                        subtype.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(subtype));
            }
            case "assistant" -> parseAssistantMessage(json, offset, length);
            case "user" -> parseUserMessage(json, offset, length);
            case "result" -> parseResult(json, offset, length);
            case "" -> new ParseProblemEvent(offset, length, "Missing 'type' field", json.toString());
            default ->
                new UnknownEvent(
                        offset,
                        length,
                        json,
                        type,
                        subtype.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(subtype));
        };
    }

    private static SystemInitEvent parseSystemInit(JsonNode json, long offset, int length) {
        String sessionId = json.path("session_id").asString("");
        List<String> tools = parseStringArray(json.path("tools"));
        List<String> skills = parseStringArray(json.path("skills"));
        List<SystemInitEvent.McpServer> mcpServers = parseMcpServers(json.path("mcp_servers"));
        String model = json.path("model").asString("");
        String permissionMode = json.path("permissionMode").asString("");

        return new SystemInitEvent(offset, length, json, sessionId, tools, skills, mcpServers, model, permissionMode);
    }

    private static List<String> parseStringArray(JsonNode node) {
        List<String> result = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode elem : node) {
                // A non-string element (an object in "skills", say) is skipped, not fatal (A6)
                if (elem.isString()) {
                    result.add(elem.asString());
                }
            }
        }
        return result;
    }

    private static List<SystemInitEvent.McpServer> parseMcpServers(JsonNode node) {
        List<SystemInitEvent.McpServer> result = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode elem : node) {
                String name = elem.path("name").asString("");
                String status = elem.path("status").asString("");
                String source = elem.path("source").asString("");
                result.add(new SystemInitEvent.McpServer(name, status, source));
            }
        }
        return result;
    }

    private static AssistantMessageEvent parseAssistantMessage(JsonNode json, long offset, int length) {
        String messageId = json.path("message").path("id").asString("");
        List<AssistantMessageEvent.ContentBlock> content = new ArrayList<>();
        JsonNode contentArray = json.path("message").path("content");
        if (contentArray.isArray()) {
            for (JsonNode block : contentArray) {
                String blockType = block.path("type").asString("");
                if ("text".equals(blockType)) {
                    content.add(new AssistantMessageEvent.TextBlock(
                            blockType, block.path("text").asString(""), block));
                } else if ("tool_use".equals(blockType)) {
                    content.add(new AssistantMessageEvent.ToolUseBlock(
                            blockType,
                            block.path("id").asString(""),
                            block.path("name").asString(""),
                            block.path("input"),
                            block));
                } else {
                    // thinking, redacted_thinking and any later block type: kept raw, not dropped (A5)
                    content.add(new AssistantMessageEvent.OtherBlock(blockType, block));
                }
            }
        }
        return new AssistantMessageEvent(offset, length, json, messageId, content);
    }

    private static UserMessageEvent parseUserMessage(JsonNode json, long offset, int length) {
        List<UserMessageEvent.ToolResultBlock> content = new ArrayList<>();
        JsonNode contentArray = json.path("message").path("content");
        if (contentArray.isArray()) {
            for (JsonNode block : contentArray) {
                if ("tool_result".equals(block.path("type").asString(""))) {
                    content.add(new UserMessageEvent.ToolResultBlock(
                            block.path("type").asString(""),
                            block.path("tool_use_id").asString(""),
                            toolResultText(block.path("content")),
                            block.path("is_error").asBoolean(false),
                            block));
                }
            }
        }
        return new UserMessageEvent(offset, length, json, content);
    }

    /**
     * A {@code tool_result}'s content as text: a string as it is, or the {@code text} blocks of an array joined
     * with newlines (A5). Other blocks, such as images, stay in the raw JSON.
     */
    static String toolResultText(JsonNode content) {
        if (content.isString()) {
            return content.asString();
        }
        if (!content.isArray()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (JsonNode part : content) {
            if ("text".equals(part.path("type").asString(""))
                    && part.path("text").isString()) {
                parts.add(part.path("text").asString());
            }
        }
        return String.join("\n", parts);
    }

    private static ResultEvent parseResult(JsonNode json, long offset, int length) {
        String subtype = json.path("subtype").asString("");
        String terminalReason = json.path("terminal_reason").asString("");
        int numTurns = json.path("num_turns").asInt(0);
        double totalCostUsd = json.path("total_cost_usd").asDouble(0.0);

        JsonNode usageNode = json.path("usage");
        ResultEvent.Usage usage = new ResultEvent.Usage(
                usageNode.path("input_tokens").asInt(0),
                usageNode.path("cache_creation_input_tokens").asInt(0),
                usageNode.path("cache_read_input_tokens").asInt(0),
                usageNode.path("output_tokens").asInt(0),
                new ResultEvent.OutputTokensDetails(usageNode
                        .path("output_tokens_details")
                        .path("thinking_tokens")
                        .asInt(0)));

        Map<String, ResultEvent.ModelUsage> modelUsage = parseModelUsage(json.path("modelUsage"));

        List<ResultEvent.PermissionDenial> permissionDenials = new ArrayList<>();
        JsonNode denialsArray = json.path("permission_denials");
        if (denialsArray.isArray()) {
            for (JsonNode denial : denialsArray) {
                permissionDenials.add(new ResultEvent.PermissionDenial(
                        denial.path("tool_name").asString(""),
                        denial.path("tool_use_id").asString(""),
                        denial.path("tool_input"),
                        denial));
            }
        }

        return new ResultEvent(
                offset,
                length,
                json,
                subtype,
                terminalReason,
                numTurns,
                totalCostUsd,
                usage,
                modelUsage,
                permissionDenials);
    }

    private static Map<String, ResultEvent.ModelUsage> parseModelUsage(JsonNode node) {
        Map<String, ResultEvent.ModelUsage> result = new HashMap<>();
        if (node.isObject()) {
            node.propertyNames().forEach(modelName -> {
                JsonNode modelNode = node.get(modelName);
                result.put(
                        modelName,
                        new ResultEvent.ModelUsage(
                                modelNode.path("inputTokens").asInt(0),
                                modelNode.path("outputTokens").asInt(0),
                                modelNode.path("cacheReadInputTokens").asInt(0),
                                modelNode.path("cacheCreationInputTokens").asInt(0),
                                modelNode.path("thinkingTokens").asInt(0),
                                modelNode.path("costUSD").asDouble(0.0)));
            });
        }
        return result;
    }
}
