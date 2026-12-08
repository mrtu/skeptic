package dev.joao.skeptic.app.api.jobs;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The replay shim's logs of a review run (X4-2): {@code work/tmp/replay-misses.jsonl}, the {@code gh} and
 * {@code linear} calls sync did not record, and {@code work/tmp/replay-repeats.jsonl}, the calls made more often than
 * recorded, which replayed the last recorded answer. A stale replay is visible only through them.
 *
 * <p>{@code work/tmp} is the agent's to write, so the files are untrusted: a link anywhere on the way is not
 * followed, at most {@link #MAX_BYTES} and {@link #MAX_ENTRIES} lines are read, a line that is not a record is
 * skipped, and the text leaves only as JSON strings.
 */
public final class ReplayLogs {

    /** The most bytes read from each file. */
    static final int MAX_BYTES = 1024 * 1024;

    /** The most records read from each file. */
    static final int MAX_ENTRIES = 500;

    /** The most characters of one argument that are sent. */
    static final int MAX_ARG_CHARS = 2000;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** One call: the CLI, its arguments and, for a repeat, which call it was and which recording it replayed. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record Call(String cli, List<String> argv, OptionalInt call, OptionalInt replayed) {
        public Call {
            argv = List.copyOf(argv);
        }
    }

    /**
     * Both logs, and whether either was cut at the limits.
     *
     * @param truncated true when a file had more than {@link #MAX_BYTES} or {@link #MAX_ENTRIES} lines
     */
    public record Logs(List<Call> misses, List<Call> repeats, boolean truncated) {
        public Logs {
            misses = List.copyOf(misses);
            repeats = List.copyOf(repeats);
        }
    }

    private ReplayLogs() {}

    /** The logs of the run directory {@code run}. Missing files are empty logs. */
    public static Logs read(Path run) {
        Path tmp = run.resolve("work").resolve("tmp");
        boolean[] truncated = {false};
        List<Call> misses = read(run, tmp.resolve("replay-misses.jsonl"), truncated);
        List<Call> repeats = read(run, tmp.resolve("replay-repeats.jsonl"), truncated);
        return new Logs(misses, repeats, truncated[0]);
    }

    private static List<Call> read(Path run, Path file, boolean[] truncated) {
        if (!noLinks(run, file)) {
            return List.of();
        }
        List<Call> calls = new ArrayList<>();
        var decoder = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
                BufferedReader lines = new BufferedReader(new InputStreamReader(capped(in, truncated), decoder))) {
            String line;
            while ((line = lines.readLine()) != null) {
                if (calls.size() == MAX_ENTRIES) {
                    truncated[0] = true;
                    break;
                }
                parse(line).ifPresent(calls::add);
            }
        } catch (IOException e) {
            // A file that went away or can't be read is an empty log
        }
        return calls;
    }

    /** Whether every element from the run directory down to {@code file} is a real directory or a regular file. */
    private static boolean noLinks(Path run, Path file) {
        if (!Files.isDirectory(run, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        Path dir = run;
        for (Path part : run.relativize(file.getParent())) {
            dir = dir.resolve(part);
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
        }
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS);
    }

    private static InputStream capped(InputStream in, boolean[] truncated) throws IOException {
        byte[] bytes = in.readNBytes(MAX_BYTES + 1);
        int length = bytes.length;
        if (length > MAX_BYTES) {
            truncated[0] = true;
            length = MAX_BYTES;
        }
        return new ByteArrayInputStream(bytes, 0, length);
    }

    /** A record with a string {@code cli} and an array of strings {@code argv}, else nothing. */
    static Optional<Call> parse(String line) {
        JsonNode node;
        try {
            node = JSON.readTree(line);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
        if (node == null || !node.isObject()) {
            return Optional.empty();
        }
        JsonNode cli = node.get("cli");
        JsonNode argv = node.get("argv");
        if (cli == null || !cli.isString() || argv == null || !argv.isArray()) {
            return Optional.empty();
        }
        List<String> args = new ArrayList<>();
        for (JsonNode arg : argv) {
            if (!arg.isString()) {
                return Optional.empty();
            }
            String text = arg.asString();
            args.add(cut(text));
        }
        return Optional.of(
                new Call(cut(cli.asString()), args, integer(node.get("call")), integer(node.get("replayedDupIndex"))));
    }

    private static String cut(String text) {
        return text.length() > MAX_ARG_CHARS ? text.substring(0, MAX_ARG_CHARS) + "..." : text;
    }

    private static OptionalInt integer(@Nullable JsonNode node) {
        return node != null && node.isInt() ? OptionalInt.of(node.asInt()) : OptionalInt.empty();
    }
}
