package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Entry;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FindingData;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FlagData;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Meta;
import dev.joao.skeptic.overlay.internal.read.ModuleData.RawQuestion;
import dev.joao.skeptic.overlay.internal.read.ModuleData.SurfaceData;
import dev.joao.skeptic.overlay.read.OverlayEvidence;
import dev.joao.skeptic.overlay.read.OverlaySurface;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;
import tools.jackson.dataformat.yaml.YAMLParser;

/**
 * Parses a module's {@code .ai/} files, in the shapes of overlay format §1.3, into {@link ModuleData} parts. Paths are
 * resolved against the module's scope path. Unknown keys are ignored. An item that lacks what it needs is dropped and
 * counted as a problem. A file that is not valid JSON or YAML, or whose top level has the wrong shape, throws
 * {@link MalformedFileException}.
 */
public final class OverlayParser {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final YAMLMapper YAML = YAMLMapper.builder().build();
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{7,40}");
    private static final int MAX_LINE_DIGITS = 9;

    /** The surface kinds a note may carry, so a file can't make a surface read as a contract or a flag. */
    private static final Set<String> SURFACE_KINDS = Set.of("route", "gql-type", "gql-field");

    private static final int MAX_MODULE_NAME = 200;

    private final int maxEntries;
    private final int maxNoteChars;

    public OverlayParser(int maxEntries, int maxNoteChars) {
        this.maxEntries = maxEntries;
        this.maxNoteChars = maxNoteChars;
    }

    /** A file that is not valid JSON or YAML, or not shaped as expected at its top level. */
    public static final class MalformedFileException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private final String reason;

        MalformedFileException(String reason) {
            super(reason);
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }

    /** A count of one kind of problem, with the first few names it concerns. */
    static final class Tally {
        private static final int EXAMPLES = 5;

        private final String what;
        private final List<String> names = new ArrayList<>();
        private int count;

        Tally(String what) {
            this.what = what;
        }

        void add(String name) {
            if (names.size() < EXAMPLES) {
                names.add(name);
            }
            count++;
        }

        void report(Consumer<String> problems) {
            if (count == 0) {
                return;
            }
            String more = count > names.size() ? ", …" : "";
            problems.accept(count + " " + what + ": " + String.join(", ", names) + more);
        }
    }

    // --- meta.json

    /**
     * {@code status.sourceHash}, {@code status.lastReviewedAt}, {@code status.lastReviewedBy}, {@code scope.path} and
     * the {@code entryPoints} questions. A top-level {@code sourceHash}, which only the root module has as its
     * snapshot base, is not the module's commit and is ignored.
     */
    public Meta meta(byte[] json, Consumer<String> problems) {
        JsonNode root = object(readTree(JSON, json, "JSON"));
        JsonNode status = root.path("status");
        Optional<String> raw = line(status, Text.MAX_NAME_CHARS, "sourceHash");
        Optional<String> hash = raw.map(s -> s.toLowerCase(Locale.ROOT))
                .filter(s -> HASH.matcher(s).matches());
        if (raw.isPresent() && hash.isEmpty()) {
            problems.accept("status.sourceHash is not a commit hash");
        }
        return new Meta(
                hash,
                line(status, 100, "lastReviewedAt"),
                line(status, MAX_MODULE_NAME, "lastReviewedBy"),
                line(root.path("scope"), Text.MAX_NAME_CHARS, "path"),
                questions(root.path("entryPoints"), problems));
    }

    // --- global-index.yaml

    /**
     * The {@code entryPoints} questions of a hand-written {@code global-index.yaml} (overlay format §1.2), files
     * relative to the repository. Everything else in it is ignored.
     */
    public List<RawQuestion> globalIndexQuestions(byte[] yaml, Consumer<String> problems) {
        rejectAliases(yaml);
        return questions(object(readTree(YAML, yaml, "YAML")).path("entryPoints"), problems);
    }

    /**
     * A map of question to a list of files. A question without files is dropped, so the file bound also bounds the
     * questions.
     */
    private List<RawQuestion> questions(JsonNode entryPoints, Consumer<String> problems) {
        List<RawQuestion> out = new ArrayList<>();
        int dropped = 0;
        Budget files = new Budget();
        for (Map.Entry<String, JsonNode> e : entryPoints.properties()) {
            String question = Text.cleanLine(e.getKey(), maxNoteChars);
            List<String> listed = new ArrayList<>();
            for (JsonNode f : e.getValue()) {
                if (f.isString() && files.take()) {
                    String file = Text.cleanLine(f.stringValue(), Text.MAX_NAME_CHARS);
                    if (!file.isEmpty()) {
                        listed.add(file);
                    }
                }
            }
            if (question.isEmpty() || listed.isEmpty()) {
                dropped++;
            } else {
                out.add(new RawQuestion(question, listed));
            }
        }
        if (dropped > 0) {
            problems.accept(dropped + " questions without text or files are ignored");
        }
        files.finish(problems, "question files");
        return List.copyOf(out);
    }

    /**
     * Refuses YAML with an alias. Aliases are never expanded, so one would read as the anchor's name. One pass over
     * the tokens.
     */
    private static void rejectAliases(byte[] yaml) {
        try (JsonParser parser = YAML.createParser(yaml)) {
            while (parser.nextToken() != null) {
                if (parser instanceof YAMLParser y && y.isCurrentAlias()) {
                    throw new MalformedFileException("aliases are not supported");
                }
            }
        } catch (JacksonException e) {
            throw new MalformedFileException("not valid YAML (line " + lineOf(e) + ")");
        }
    }

    // --- index.json

    /**
     * The {@code symbols} entries. Each has a {@code name} and {@code kind}, a {@code file} relative to the scope path,
     * {@code contract}, {@code logic} and {@code flags}.
     *
     * @param scope the module's scope path, ending in {@code /}, or empty for the root module
     */
    public List<Entry> index(byte[] json, String scope, Consumer<String> problems) {
        JsonNode root = object(readTree(JSON, json, "JSON"));
        Capped<Entry> out = new Capped<>();
        Budget flags = new Budget();
        for (JsonNode s : root.path("symbols")) {
            out.offer(entry(s, scope, flags));
        }
        List<Entry> entries = out.finish(problems, "symbol entries", "without a name");
        flags.finish(problems, "flags");
        return entries;
    }

    private Optional<Entry> entry(JsonNode node, String scope, Budget budget) {
        Optional<String> name = line(node, Text.MAX_NAME_CHARS, "name");
        if (!node.isObject() || name.isEmpty()) {
            return Optional.empty();
        }
        String kind = line(node, 100, "kind").orElse("");
        List<FlagData> flags = new ArrayList<>();
        for (JsonNode f : node.path("flags")) {
            if (budget.take()) {
                flag(f, scope).ifPresent(flags::add);
            }
        }
        return Optional.of(new Entry(
                name.get(),
                kind,
                EntryName.parse(name.get(), kind),
                line(node, Text.MAX_NAME_CHARS, "file").flatMap(f -> ModulePaths.resolve(scope, f)),
                note(node, "contract"),
                note(node, "logic"),
                flags));
    }

    /** A flag {@code {note, at}}, or a bare note. Its evidence is the first {@code file:line} in the cut note. */
    private Optional<FlagData> flag(JsonNode node, String scope) {
        Optional<String> note = node.isString()
                ? Optional.of(Text.clean(node.stringValue(), maxNoteChars)).filter(s -> !s.isEmpty())
                : note(node, "note");
        if (note.isEmpty()) {
            return Optional.empty();
        }
        Optional<OverlayEvidence> location = evidence(note.get(), scope);
        return Optional.of(new FlagData(
                note.get(), location.map(OverlayEvidence::toString).orElse(""), location, line(node, 100, "at")));
    }

    // --- findings.json

    /**
     * The {@code findings}. Evidence is a list of {@code file:line} or {@code file:start-end} strings, relative to the
     * scope path or, with a leading {@code /}, to the repository.
     */
    public List<FindingData> findings(byte[] json, String scope, Consumer<String> problems) {
        JsonNode root = object(readTree(JSON, json, "JSON"));
        Capped<FindingData> out = new Capped<>();
        Budget evidence = new Budget();
        Tally badEvidence = new Tally("evidence items that are not file:line are ignored");
        for (JsonNode f : root.path("findings")) {
            out.offer(finding(f, scope, evidence, badEvidence));
        }
        List<FindingData> list = out.finish(problems, "findings", "without an id or summary");
        evidence.finish(problems, "evidence locations");
        badEvidence.report(problems);
        return list;
    }

    private Optional<FindingData> finding(JsonNode node, String scope, Budget budget, Tally bad) {
        Optional<String> id = line(node, 200, "id");
        Optional<String> summary = note(node, "summary");
        if (!node.isObject() || id.isEmpty() || summary.isEmpty()) {
            return Optional.empty();
        }
        List<OverlayEvidence> evidence = new ArrayList<>();
        for (JsonNode e : node.path("evidence")) {
            if (!budget.take()) {
                continue;
            }
            // Cut first: the parse must never see an unbounded string
            String raw = e.isString() ? Text.cleanLine(e.stringValue(), Text.MAX_NAME_CHARS) : "";
            Optional<OverlayEvidence> parsed = findingEvidence(scope, raw);
            if (parsed.isPresent()) {
                evidence.add(parsed.get());
            } else {
                bad.add(id.get());
            }
        }
        Optional<String> sourceHash = line(node, Text.MAX_NAME_CHARS, "sourceHash")
                .map(s -> s.toLowerCase(Locale.ROOT))
                .filter(s -> HASH.matcher(s).matches());
        return Optional.of(new FindingData(
                id.get(),
                line(node, 100, "status").orElse("reported"),
                summary.get(),
                line(node, 100, "kind"),
                line(node, 100, "severity"),
                sourceHash,
                evidence));
    }

    /**
     * One finding evidence string, as the CLI's {@code EVIDENCE} expression reads it: everything before the last colon
     * is the file, after it a line or a {@code start-end} range.
     */
    static Optional<OverlayEvidence> findingEvidence(String scope, String raw) {
        int colon = raw.lastIndexOf(':');
        if (colon <= 0) {
            return Optional.empty();
        }
        String spec = raw.substring(colon + 1);
        int dash = spec.indexOf('-');
        OptionalInt start = number(dash < 0 ? spec : spec.substring(0, dash));
        OptionalInt end = dash < 0 ? start : number(spec.substring(dash + 1));
        if (start.isEmpty() || end.isEmpty() || start.getAsInt() < 1 || end.getAsInt() < start.getAsInt()) {
            return Optional.empty();
        }
        return ModulePaths.resolve(scope, raw.substring(0, colon))
                .map(file -> new OverlayEvidence(file, start.getAsInt(), end.getAsInt()));
    }

    /** One to nine ASCII digits. */
    private static OptionalInt number(String s) {
        if (s.isEmpty() || s.length() > MAX_LINE_DIGITS) {
            return OptionalInt.empty();
        }
        for (int i = 0; i < s.length(); i++) {
            if (!isAsciiDigit(s.charAt(i))) {
                return OptionalInt.empty();
            }
        }
        return OptionalInt.of(Integer.parseInt(s));
    }

    // --- surfaces.json

    /**
     * The {@code entries}: {@code kind}, {@code name} ({@code ANY /public/**} for a route, {@code Mutation.addX} for a
     * GraphQL field), {@code file} relative to the scope path, and {@code line}.
     */
    public List<SurfaceData> surfaces(byte[] json, String module, String scope, Consumer<String> problems) {
        JsonNode root = object(readTree(JSON, json, "JSON"));
        Capped<SurfaceData> out = new Capped<>();
        Tally unknown = new Tally("surfaces of an unknown kind are ignored");
        for (JsonNode s : root.path("entries")) {
            Optional<String> kind = line(s, 100, "kind");
            if (kind.isPresent() && !SURFACE_KINDS.contains(kind.get())) {
                unknown.add(kind.get());
            } else {
                out.offer(surface(s, kind, module, scope));
            }
        }
        unknown.report(problems);
        return out.finish(problems, "surfaces", "without a kind, name, file or line");
    }

    private static Optional<SurfaceData> surface(JsonNode node, Optional<String> kind, String module, String scope) {
        Optional<RepoPath> file = line(node, Text.MAX_NAME_CHARS, "file").flatMap(f -> ModulePaths.resolve(scope, f));
        OptionalInt line = positive(node, "line");
        Optional<String> name = line(node, Text.MAX_NAME_CHARS, "name");
        if (kind.isEmpty() || file.isEmpty() || line.isEmpty() || name.isEmpty()) {
            return Optional.empty();
        }
        return switch (kind.get()) {
            case "route" -> Optional.of(route(name.get(), module, file.get(), line.getAsInt()));
            case "gql-field" -> gqlField(name.get(), module, file.get(), line.getAsInt());
            default ->
                Optional.of(new SurfaceData(kind.get(), name.get(), file.get(), line.getAsInt(), Optional.empty()));
        };
    }

    /** {@code GET /api/x}, or a path alone. */
    private static SurfaceData route(String name, String module, RepoPath file, int line) {
        String[] parts = name.split(" ", 2);
        Optional<String> verb = Optional.empty();
        String path = name;
        if (parts.length == 2 && !parts[0].startsWith("/")) {
            verb = Optional.of(parts[0].toUpperCase(Locale.ROOT));
            path = parts[1].strip();
        }
        String label = verb.map(v -> v + " ").orElse("") + path;
        return new SurfaceData(
                "route", label, file, line, Optional.of(new OverlaySurface.Route(module, verb, path, file, line)));
    }

    /** {@code Type.field}. */
    private static Optional<SurfaceData> gqlField(String name, String module, RepoPath file, int line) {
        int dot = name.indexOf('.');
        if (dot <= 0 || dot == name.length() - 1) {
            return Optional.empty();
        }
        String type = name.substring(0, dot);
        String field = name.substring(dot + 1);
        return Optional.of(new SurfaceData(
                "gql-field",
                name,
                file,
                line,
                Optional.of(new OverlaySurface.GqlField(module, type, field, file, line))));
    }

    // --- deps.json

    /**
     * The modules of {@code outbound}: each item's {@code targetAi} ({@code polymon/model/.ai}) as the module
     * directory, or its {@code target}, or the {@code module} some older modules write. {@code inbound} and
     * {@code internal} are ignored.
     */
    public List<String> dependencies(byte[] json, Consumer<String> problems) {
        JsonNode root = object(readTree(JSON, json, "JSON"));
        Capped<String> out = new Capped<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode d : root.path("outbound")) {
            Optional<String> module = line(d, MAX_MODULE_NAME, "targetAi")
                    .map(OverlayParser::moduleOfAi)
                    .or(() -> line(d, MAX_MODULE_NAME, "target"))
                    .or(() -> line(d, MAX_MODULE_NAME, "module"));
            if (module.isEmpty() || seen.add(module.get())) {
                out.offer(module);
            }
        }
        return out.finish(problems, "dependencies", "without a target");
    }

    /** {@code polymon/model/.ai} is {@code polymon/model}, and {@code .ai} the root module {@code .}. */
    private static String moduleOfAi(String ai) {
        String s = ai.endsWith("/") ? ai.substring(0, ai.length() - 1) : ai;
        if (s.equals(".ai")) {
            return ".";
        }
        return s.endsWith("/.ai") ? s.substring(0, s.length() - "/.ai".length()) : s;
    }

    // --- helpers

    /**
     * The first {@code file:line} in a note, its path resolved as {@link ModulePaths#resolveLoose} does: a run of path
     * characters ending in a dot and an extension of ASCII letters and digits, a colon, and one to nine digits, with a
     * line of at least 1. One pass over the text, each character looked at a bounded number of times, so its time is
     * linear whatever the input.
     */
    static Optional<OverlayEvidence> evidence(String text, String scope) {
        int runStart = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != ':') {
                if (!isPathChar(c)) {
                    runStart = i + 1;
                }
                continue;
            }
            Optional<OverlayEvidence> found = fileLineAt(text, runStart, i, scope);
            if (found.isPresent()) {
                return found;
            }
            runStart = i + 1;
        }
        return Optional.empty();
    }

    /** The {@code file:line} whose path runs from {@code start} to the colon at {@code colon}, if it is one. */
    private static Optional<OverlayEvidence> fileLineAt(String text, int start, int colon, String scope) {
        int ext = colon;
        while (ext > start && isAsciiAlphanumeric(text.charAt(ext - 1))) {
            ext--;
        }
        // An extension of one character at least, after a dot that has a path character before it
        if (ext == colon || ext - 1 <= start || text.charAt(ext - 1) != '.') {
            return Optional.empty();
        }
        int end = colon + 1;
        while (end < text.length() && end - colon - 1 < MAX_LINE_DIGITS && isAsciiDigit(text.charAt(end))) {
            end++;
        }
        if (end == colon + 1) {
            return Optional.empty();
        }
        int line = Integer.parseInt(text.substring(colon + 1, end));
        if (line < 1) {
            return Optional.empty();
        }
        return ModulePaths.resolveLoose(scope, text.substring(start, colon)).map(f -> new OverlayEvidence(f, line));
    }

    /** Characters a path of evidence may hold: anything but whitespace, colons, parentheses, brackets and commas. */
    private static boolean isPathChar(char c) {
        return c != ' '
                && c != '\t'
                && c != '\n'
                && c != '\u000B'
                && c != '\f'
                && c != '\r'
                && c != ':'
                && c != ','
                && c != '('
                && c != ')'
                && c != '['
                && c != ']';
    }

    private static boolean isAsciiAlphanumeric(char c) {
        return isAsciiDigit(c) || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * Items of one kind nested in a file's entries (flags, evidence, question files), bound per file as the entries
     * are: past the bound they are counted, not parsed, and the count is reported once.
     */
    private final class Budget {
        private int taken;
        private int over;

        boolean take() {
            if (taken < maxEntries) {
                taken++;
                return true;
            }
            over++;
            return false;
        }

        void finish(Consumer<String> problems, String what) {
            if (over > 0) {
                problems.accept(over + " " + what + " past the limit of " + maxEntries + " are ignored");
            }
        }
    }

    /** Collects items up to the entry limit, counting what was dropped and what was past the limit. */
    private final class Capped<T> {
        private final List<T> items = new ArrayList<>();
        private int dropped;
        private int over;

        void offer(Optional<T> item) {
            if (item.isEmpty()) {
                dropped++;
            } else if (items.size() < maxEntries) {
                items.add(item.get());
            } else {
                over++;
            }
        }

        List<T> finish(Consumer<String> problems, String what, String whyDropped) {
            if (dropped > 0) {
                problems.accept(dropped + " " + what + " " + whyDropped + " are ignored");
            }
            if (over > 0) {
                problems.accept(over + " " + what + " past the limit of " + maxEntries + " are ignored");
            }
            return List.copyOf(items);
        }
    }

    private Optional<String> note(JsonNode node, String key) {
        JsonNode v = node.path(key);
        if (v.isString()) {
            String text = Text.clean(v.stringValue(), maxNoteChars);
            if (!text.isEmpty()) {
                return Optional.of(text);
            }
        }
        return Optional.empty();
    }

    private static Optional<String> line(JsonNode node, int max, String key) {
        JsonNode v = node.path(key);
        if (v.isString()) {
            String text = Text.cleanLine(v.stringValue(), max);
            if (!text.isEmpty()) {
                return Optional.of(text);
            }
        }
        return Optional.empty();
    }

    private static OptionalInt positive(JsonNode node, String key) {
        JsonNode v = node.path(key);
        if (v.isIntegralNumber() && v.canConvertToInt() && v.intValue() >= 1) {
            return OptionalInt.of(v.intValue());
        }
        return OptionalInt.empty();
    }

    private static JsonNode readTree(tools.jackson.databind.ObjectMapper mapper, byte[] bytes, String format) {
        try {
            return mapper.readTree(bytes);
        } catch (JacksonException e) {
            throw new MalformedFileException("not valid " + format + " (line " + lineOf(e) + ")");
        }
    }

    private static String lineOf(JacksonException e) {
        var location = e.getLocation();
        return location == null ? "?" : String.valueOf(location.getLineNr());
    }

    private static JsonNode object(JsonNode node) {
        if (!node.isObject()) {
            throw new MalformedFileException("the top level is not an object");
        }
        return node;
    }
}
