package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.workflows.text.Credentials;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Slices of a job's {@code trace.jsonl}, the agent's raw stream, for a step's input and result (UX §4, wave UXa review
 * X-1). The stream is untrusted and holds what the UI must never show, so a slice never carries a raw line: each line
 * is parsed and rebuilt with only the blocks a step shows, each cleaned and cut.
 *
 * <ul>
 *   <li>An {@code assistant} event keeps its {@code text} and {@code tool_use} blocks. Thinking and every other block
 *       go.
 *   <li>A {@code user} event keeps its {@code tool_result} blocks, as text. Its own text (the prompt, the addendum)
 *       and images go.
 *   <li>Every other event ({@code system/init} with its environment and tools, {@code result}, anything new) is an
 *       empty line, so its offset is still answered, with nothing in it.
 * </ul>
 *
 * <p>Every string is cleaned ({@link TraceText}), and the run's own paths and the home directory are hidden: a
 * {@code file_path} or {@code path} is shown relative to the repository, after {@code (work) } for the work
 * directory, or as {@code (outside the run)}, and anywhere else the run directory and the home directory are replaced
 * where they appear. A text, a result or a tool's input is cut to {@link #STEP_BYTES}, so a step's detail is at most a
 * few kilobytes. Only this job's file is read, never through a link, and a slice never reads past
 * {@link #MAX_LINE_BYTES} for one line or {@link #MAX_LINES} lines.
 */
final class TraceSlices {

    /** The most a text, a tool result or a tool's input shows, in UTF-8 bytes (UX §4: 4 KB). */
    static final int STEP_BYTES = 4_096;

    /**
     * The most characters of one string looked at before it is cleaned and cut to {@link #STEP_BYTES}: the cleaner
     * looks at four characters a byte, and a path or a secret near the cut is still found whole.
     */
    static final int HIDE_CHARS = 4 * STEP_BYTES + 1_024;

    /**
     * The most one rebuilt line answers, in UTF-8 bytes, however many blocks it has: the blocks after are left out and
     * counted (wave UXb review, a slice bounded by what it answers).
     */
    static final int LINE_BYTES = 4 * STEP_BYTES;

    /** A tool's name or a block id: short and plain. */
    static final int NAME_BYTES = 120;

    /** The most lines one slice answers. */
    static final int MAX_LINES = 200;

    /** The most bytes one slice reads, as the contract's {@code maxBytes} allows. */
    static final int MAX_BYTES = 1_048_576;

    /** The default of {@code maxBytes}. */
    static final int DEFAULT_BYTES = 65_536;

    /**
     * The most bytes read to finish the line a slice starts with, which may hold a large tool result. A longer line
     * is answered empty.
     */
    static final int MAX_LINE_BYTES = 8 * 1_048_576;

    static final String OUTSIDE = "(outside the run)";
    static final String WORK_PREFIX = "(work) ";

    private static final Set<String> PATH_KEYS = Set.of("file_path", "path", "notebook_path");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    /** The contract's trace line. {@code text} is a rebuilt event, or empty. */
    record Line(long byteOffset, String text) {}

    /** The contract's trace slice. */
    record Slice(long fromByte, long toByte, long totalBytes, List<Line> lines) {
        Slice {
            lines = List.copyOf(lines);
        }
    }

    /** Why a slice can't be answered. */
    static final class OutsideTrace extends RuntimeException {
        private static final long serialVersionUID = 1L;

        OutsideTrace(String message) {
            super(message);
        }
    }

    private final Path run;
    private final Path repo;
    private final Path work;
    private final Optional<String> home;

    /** Over the run directory {@code <runRoot>/<job>}. */
    TraceSlices(Path run, Optional<String> home) {
        this.run = run.toAbsolutePath().normalize();
        this.repo = this.run.resolve("repo");
        this.work = this.run.resolve("work");
        this.home = home.filter(h -> h.length() > 1);
    }

    /** The trace file, when it is a regular file in a real run directory. */
    Optional<Path> trace() {
        Path file = run.resolve("trace.jsonl");
        if (!Files.isDirectory(run, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        return Optional.of(file);
    }

    /**
     * The whole lines from {@code fromByte} on, within {@code maxBytes}. A slice that starts inside a line skips to
     * the next one. The first line is read to its end even past {@code maxBytes}, so a step's event is always whole.
     *
     * @throws OutsideTrace for an offset past the end of the file
     */
    Slice read(Path file, long fromByte, int maxBytes) throws IOException {
        try (SeekableByteChannel channel =
                Files.newByteChannel(file, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
            long total = channel.size();
            if (fromByte > total) {
                throw new OutsideTrace("fromByte " + fromByte + " is past the end of the trace, " + total + " bytes");
            }
            long start = fromByte;
            if (start > 0 && byteAt(channel, start - 1) != '\n') {
                start = nextLineStart(channel, start, total);
            }
            List<Line> lines = new ArrayList<>();
            long position = start;
            long windowEnd = Math.min(total, start + maxBytes);
            while (position < total && lines.size() < MAX_LINES) {
                boolean first = lines.isEmpty();
                if (!first && position >= windowEnd) {
                    break;
                }
                long limit = first ? Math.min(total, position + Math.max(maxBytes, MAX_LINE_BYTES)) : windowEnd;
                Optional<byte[]> raw = line(channel, position, limit);
                if (raw.isEmpty()) {
                    if (first && limit < total) {
                        // One line longer than anything read for it: answered empty, the next slice goes on after it
                        lines.add(new Line(position, ""));
                        position = nextLineStart(channel, position, total);
                    }
                    // Otherwise a line still being written, or one past the window: the next slice reads it
                    break;
                }
                lines.add(new Line(position, rebuild(new String(raw.get(), StandardCharsets.UTF_8))));
                position += raw.get().length + 1L;
            }
            return new Slice(fromByte, Math.max(position, start), total, lines);
        }
    }

    /** The line at {@code from} without its newline, empty when no newline comes before {@code limit}. */
    private static Optional<byte[]> line(SeekableByteChannel channel, long from, long limit) throws IOException {
        channel.position(from);
        ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        long position = from;
        while (position < limit) {
            buffer.clear();
            buffer.limit((int) Math.min(buffer.capacity(), limit - position));
            int read = channel.read(buffer);
            if (read <= 0) {
                return Optional.empty();
            }
            buffer.flip();
            while (buffer.hasRemaining()) {
                byte b = buffer.get();
                if (b == '\n') {
                    return Optional.of(out.toByteArray());
                }
                out.write(b);
            }
            position += read;
        }
        return Optional.empty();
    }

    private static int byteAt(SeekableByteChannel channel, long at) throws IOException {
        channel.position(at);
        ByteBuffer one = ByteBuffer.allocate(1);
        return channel.read(one) == 1 ? one.get(0) : -1;
    }

    /** The offset just after the next newline at or after {@code from}, or the end of the file. */
    private static long nextLineStart(SeekableByteChannel channel, long from, long total) throws IOException {
        channel.position(from);
        ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
        long position = from;
        while (position < total) {
            buffer.clear();
            int read = channel.read(buffer);
            if (read <= 0) {
                break;
            }
            buffer.flip();
            for (int i = 0; i < read; i++) {
                if (buffer.get(i) == '\n') {
                    return position + i + 1;
                }
            }
            position += read;
        }
        return total;
    }

    /** One raw stream line as a slice shows it: the blocks a step shows, cleaned, or empty. */
    String rebuild(String raw) {
        JsonNode event;
        try {
            event = JSON.readTree(raw);
        } catch (JacksonException e) {
            return "";
        }
        if (event == null || !event.isObject()) {
            return "";
        }
        String type = str(event.path("type"));
        JsonNode content = event.path("message").path("content");
        if (!content.isArray()) {
            return "";
        }
        ArrayNode kept = NODES.arrayNode();
        int bytes = 0;
        int left = 0;
        for (JsonNode block : content) {
            String shape = type + "/" + str(block.path("type"));
            if (!SHOWN.contains(shape)) {
                // Thinking, images, a user's own text, anything else: never shown
                continue;
            }
            if (left == 0) {
                ObjectNode shown = block(shape, block);
                int size = JSON.writeValueAsString(shown).getBytes(StandardCharsets.UTF_8).length;
                if (bytes + size <= LINE_BYTES) {
                    kept.add(shown);
                    bytes += size;
                    continue;
                }
            }
            // Past the line's bound: this block and every shown one after are counted, not rebuilt
            left++;
        }
        if (left > 0) {
            kept.add(NODES.objectNode().put("type", "text").put("text", "… " + left + " more blocks not shown"));
        }
        if (kept.isEmpty()) {
            return "";
        }
        ObjectNode out = NODES.objectNode().put("type", type);
        out.putObject("message").set("content", kept);
        return JSON.writeValueAsString(out);
    }

    /** The blocks a step shows, as {@code <event type>/<block type>}. */
    private static final Set<String> SHOWN = Set.of("assistant/text", "assistant/tool_use", "user/tool_result");

    /** One block of a {@link #SHOWN} shape, rebuilt with its strings cleaned and cut. */
    private ObjectNode block(String shape, JsonNode block) {
        return switch (shape) {
            case "assistant/text" -> NODES.objectNode().put("type", "text").put("text", text(block.path("text")));
            case "assistant/tool_use" ->
                NODES.objectNode()
                        .put("type", "tool_use")
                        .put("id", name(block.path("id")))
                        .put("name", name(block.path("name")))
                        .set("input", input(block.path("input")));
            default ->
                NODES.objectNode()
                        .put("type", "tool_result")
                        .put("tool_use_id", name(block.path("tool_use_id")))
                        .put(
                                "is_error",
                                block.path("is_error").isBoolean()
                                        && block.path("is_error").booleanValue())
                        .put("content", text(result(block.path("content"))));
        };
    }

    private static String str(JsonNode node) {
        return node.isString() ? node.asString() : "";
    }

    /** A tool result's text: a string, or the text parts of an array. */
    private static JsonNode result(JsonNode content) {
        if (content.isString()) {
            return content;
        }
        if (content.isArray()) {
            List<String> parts = new ArrayList<>();
            for (JsonNode part : content) {
                if ("text".equals(str(part.path("type"))) && part.path("text").isString()) {
                    parts.add(part.path("text").asString());
                }
            }
            return NODES.stringNode(String.join("\n", parts));
        }
        return NODES.stringNode("");
    }

    private String text(JsonNode node) {
        return TraceText.clean(hide(node.isString() ? node.asString() : ""), STEP_BYTES);
    }

    private static String name(JsonNode node) {
        return TraceText.clean(node.isString() ? node.asString() : "", NAME_BYTES);
    }

    /** A tool's input with every string cleaned and paths hidden, or its cut text when that is too long. */
    private JsonNode input(JsonNode input) {
        JsonNode cleaned = cleanTree(input, null, 0);
        String json = JSON.writeValueAsString(cleaned);
        if (json.getBytes(StandardCharsets.UTF_8).length <= STEP_BYTES) {
            return cleaned;
        }
        return NODES.stringNode(TraceText.clean(json, STEP_BYTES));
    }

    /** A copy of {@code node} with every key and string cleaned, bounded in depth. */
    private JsonNode cleanTree(JsonNode node, @org.jspecify.annotations.Nullable String key, int depth) {
        if (depth > 16) {
            return NODES.stringNode("…");
        }
        if (node.isObject()) {
            ObjectNode out = NODES.objectNode();
            for (Map.Entry<String, JsonNode> field : node.properties()) {
                String name = TraceText.clean(field.getKey(), NAME_BYTES);
                out.set(name, cleanTree(field.getValue(), field.getKey(), depth + 1));
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = NODES.arrayNode();
            for (JsonNode item : node) {
                out.add(cleanTree(item, null, depth + 1));
            }
            return out;
        }
        if (node.isString()) {
            String value = node.asString();
            String shown = key != null && PATH_KEYS.contains(key) ? path(value) : hide(value);
            return NODES.stringNode(TraceText.clean(shown, STEP_BYTES));
        }
        if (node.isNumber() || node.isBoolean() || node.isNull()) {
            return node;
        }
        return NODES.nullNode();
    }

    /**
     * A path as the live trace shows it: relative to the repository, after {@code (work) } in the work directory,
     * else {@code (outside the run)}. Lexical only, links are not followed.
     */
    String path(String raw) {
        if (raw.strip().startsWith("~")) {
            // The shell reads it as the home directory, so it is never a path in the run, as the steps say (F25-6)
            return OUTSIDE;
        }
        Path parsed;
        try {
            parsed = Path.of(raw.strip());
        } catch (InvalidPathException e) {
            return OUTSIDE;
        }
        if (raw.isBlank()) {
            return OUTSIDE;
        }
        Path absolute = (parsed.isAbsolute() ? parsed : repo.resolve(parsed)).normalize();
        if (absolute.startsWith(repo)) {
            String relative = repo.relativize(absolute).toString();
            return relative.isEmpty() ? "." : relative;
        }
        if (absolute.startsWith(work)) {
            return WORK_PREFIX + work.relativize(absolute);
        }
        return OUTSIDE;
    }

    /**
     * Credentials hidden as the live trace's steps hide them (wave UXb review, F25-6), then the run's directories and
     * the home directory replaced wherever they appear in a string. Only the start of a long string is looked at: what
     * is shown is cut to {@link #STEP_BYTES} after.
     */
    String hide(String text) {
        String head = text.length() > HIDE_CHARS ? text.substring(0, HIDE_CHARS) : text;
        String out = Credentials.hide(head);
        out = out.replace(repo + "/", "").replace(repo.toString(), ".");
        out = out.replace(work + "/", WORK_PREFIX).replace(work.toString(), WORK_PREFIX.strip());
        out = out.replace(run.toString(), "(run)");
        if (home.isPresent()) {
            out = out.replace(home.get(), "~");
        }
        return out;
    }
}
