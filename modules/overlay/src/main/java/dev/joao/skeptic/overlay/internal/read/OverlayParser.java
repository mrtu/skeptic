package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Decl;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Entry;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FindingData;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FlagData;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Meta;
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
 * Parses the overlay's files into {@link ModuleData} parts. Unknown keys are ignored, and a few spellings of each key
 * are accepted. An entry that lacks what it needs is dropped and counted as a problem. A file that is not valid JSON or
 * YAML, or whose top level has the wrong shape, throws {@link MalformedFileException}.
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

    // --- global-index.yaml

    /**
     * The modules of {@code global-index.yaml}, in file order, without duplicates. Problems are counted per kind, so
     * a file of many bad modules gives a few errors, never one per module.
     */
    public List<Decl> globalIndex(byte[] yaml, int maxModules, Consumer<String> problems) {
        rejectAliases(yaml);
        JsonNode root = readTree(YAML, yaml, "YAML");
        JsonNode modules = root.path("modules");
        List<Decl> decls = new ArrayList<>();
        Tally nameless = new Tally("modules without a name are ignored");
        Tally noScope = new Tally("modules without a usable scope path are ignored");
        if (modules.isArray()) {
            for (JsonNode m : modules) {
                decl(m, Optional.empty(), nameless, noScope).ifPresent(decls::add);
            }
        } else if (modules.isObject()) {
            for (Map.Entry<String, JsonNode> e : modules.properties()) {
                decl(e.getValue(), Optional.of(e.getKey()), nameless, noScope).ifPresent(decls::add);
            }
        } else {
            throw new MalformedFileException("no modules list");
        }
        List<Decl> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Tally twice = new Tally("modules listed twice, only the first of each is kept");
        int over = 0;
        for (Decl d : decls) {
            if (!seen.add(d.name())) {
                twice.add(d.name());
            } else if (out.size() < maxModules) {
                out.add(d);
            } else {
                over++;
            }
        }
        nameless.report(problems);
        noScope.report(problems);
        twice.report(problems);
        if (over > 0) {
            problems.accept(over + " modules past the limit of " + maxModules + " are ignored");
        }
        return out;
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

        void add() {
            count++;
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
            String examples = names.isEmpty() ? "" : ": " + String.join(", ", names) + more;
            problems.accept(count + " " + what + examples);
        }
    }

    /**
     * Refuses YAML with an alias. Aliases are never expanded, so one would read as the anchor's name, such as
     * {@code scopePath: *base} as a scope {@code base/}. One pass over the tokens.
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

    private Optional<Decl> decl(JsonNode node, Optional<String> key, Tally nameless, Tally noScope) {
        Optional<String> name = key.map(k -> Text.cleanLine(k, MAX_MODULE_NAME))
                .filter(s -> !s.isEmpty())
                .or(() -> line(node, MAX_MODULE_NAME, "name", "module", "id"));
        if (name.isEmpty()) {
            nameless.add();
            return Optional.empty();
        }
        List<String> scopes = new ArrayList<>();
        if (node.isString()) {
            scope(node.stringValue()).ifPresent(scopes::add);
        }
        for (String k : List.of("scopePath", "scope", "path")) {
            if (node.path(k).isString()) {
                scope(node.path(k).stringValue()).ifPresent(scopes::add);
            }
        }
        for (String k : List.of("scopePaths", "scopes", "paths")) {
            for (JsonNode s : node.path(k)) {
                if (s.isString() && scopes.size() < maxEntries) {
                    scope(s.stringValue()).ifPresent(scopes::add);
                }
            }
        }
        List<String> distinct = scopes.stream().distinct().toList();
        if (distinct.isEmpty()) {
            noScope.add(name.get());
            return Optional.empty();
        }
        Optional<String> dir = line(node, Text.MAX_NAME_CHARS, "dir", "directory", "overlayDir")
                .flatMap(OverlayParser::relativeDir);
        String first = distinct.getFirst();
        return Optional.of(new Decl(name.get(), distinct, dir.orElse(first.substring(0, first.length() - 1))));
    }

    private static Optional<String> scope(String raw) {
        String s = Text.cleanLine(raw, Text.MAX_NAME_CHARS);
        while (s.startsWith("./")) {
            s = s.substring(2);
        }
        return relativeDir(s).map(d -> d + "/");
    }

    private static Optional<String> relativeDir(String raw) {
        String s = raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
        try {
            return Optional.of(RepoPath.of(s).value());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    // --- meta.json

    public Meta meta(byte[] json, Consumer<String> problems) {
        JsonNode root = object(readTree(JSON, json, "JSON"));
        Optional<String> raw = line(root, Text.MAX_NAME_CHARS, "sourceHash", "source_hash");
        Optional<String> hash = raw.map(s -> s.toLowerCase(Locale.ROOT))
                .filter(s -> HASH.matcher(s).matches());
        if (raw.isPresent() && hash.isEmpty()) {
            problems.accept("sourceHash is not a commit hash");
        }
        Optional<String> reviewedAt = line(root, 100, "reviewedAt", "reviewed_at", "lastReviewed", "updatedAt");
        return new Meta(hash, reviewedAt);
    }

    // --- index.json

    public List<Entry> index(byte[] json, Consumer<String> problems) {
        JsonNode root = readTree(JSON, json, "JSON");
        JsonNode symbols = root.isArray() ? root : object(root).path("symbols");
        Capped<Entry> out = new Capped<>();
        Budget flags = new Budget();
        if (symbols.isObject()) {
            for (Map.Entry<String, JsonNode> e : symbols.properties()) {
                out.offer(entry(e.getValue(), Optional.of(e.getKey()), flags));
            }
        } else {
            for (JsonNode s : symbols) {
                out.offer(entry(s, Optional.empty(), flags));
            }
        }
        List<Entry> entries = out.finish(problems, "symbol entries", "without a usable symbol");
        flags.finish(problems, "flags");
        return entries;
    }

    private Optional<Entry> entry(JsonNode node, Optional<String> key, Budget budget) {
        if (!node.isObject()) {
            return Optional.empty();
        }
        Optional<String> raw = line(node, Text.MAX_NAME_CHARS, "symbol", "id", "fqn", "name")
                .or(() -> key.map(k -> Text.cleanLine(k, Text.MAX_NAME_CHARS)));
        Optional<OverlaySymbolName> name = raw.flatMap(OverlaySymbolName::parse);
        if (raw.isEmpty() || name.isEmpty()) {
            return Optional.empty();
        }
        List<FlagData> flags = new ArrayList<>();
        for (JsonNode f : node.path("flags")) {
            if (budget.take()) {
                flag(f).ifPresent(flags::add);
            }
        }
        return Optional.of(new Entry(
                raw.get(),
                name.get(),
                path(node, "file", "path", "source"),
                note(node, "contract"),
                note(node, "logic"),
                flags));
    }

    private Optional<FlagData> flag(JsonNode node) {
        if (node.isString()) {
            String text = Text.clean(node.stringValue(), maxNoteChars);
            Optional<OverlayEvidence> location = evidence(text);
            return text.isEmpty()
                    ? Optional.empty()
                    : Optional.of(new FlagData(
                            text, location.map(OverlayEvidence::toString).orElse(""), location));
        }
        Optional<String> note = note(node, "note", "text", "flag", "reason");
        if (note.isEmpty()) {
            return Optional.empty();
        }
        String evidence = line(node, Text.MAX_NAME_CHARS, "evidence", "where").orElse("");
        Optional<OverlayEvidence> location = evidence(evidence).or(() -> evidence(note.get()));
        return Optional.of(new FlagData(note.get(), evidence, location));
    }

    // --- findings.json

    public List<FindingData> findings(byte[] json, Consumer<String> problems) {
        JsonNode root = readTree(JSON, json, "JSON");
        JsonNode findings = root.isArray() ? root : object(root).path("findings");
        Capped<FindingData> out = new Capped<>();
        Budget evidence = new Budget();
        for (JsonNode f : findings) {
            out.offer(finding(f, evidence));
        }
        List<FindingData> list = out.finish(problems, "findings", "without an id or summary");
        evidence.finish(problems, "evidence locations");
        return list;
    }

    private Optional<FindingData> finding(JsonNode node, Budget budget) {
        Optional<String> id = line(node, 200, "id", "findingId");
        Optional<String> summary = note(node, "summary", "title", "description");
        if (!node.isObject() || id.isEmpty() || summary.isEmpty()) {
            return Optional.empty();
        }
        List<OverlayEvidence> evidence = new ArrayList<>();
        for (JsonNode e : node.path("evidence")) {
            if (!budget.take()) {
                continue;
            }
            if (e.isString()) {
                // Cut first: the search must never see an unbounded string
                evidence(Text.cleanLine(e.stringValue(), Text.MAX_NAME_CHARS)).ifPresent(evidence::add);
            } else {
                evidenceOf(e).ifPresent(evidence::add);
            }
        }
        Optional<OverlayEvidence> own = evidence.isEmpty() ? evidenceOf(node) : Optional.empty();
        if (own.isPresent() && budget.take()) {
            evidence.add(own.get());
        }
        return Optional.of(new FindingData(
                id.get(),
                line(node, 100, "status", "state").orElse("reported"),
                summary.get(),
                line(node, 100, "kind", "category"),
                line(node, 100, "severity"),
                line(node, Text.MAX_NAME_CHARS, "symbol"),
                evidence));
    }

    private static Optional<OverlayEvidence> evidenceOf(JsonNode node) {
        Optional<RepoPath> file = path(node, "file", "path");
        OptionalInt line = positive(node, "line", "startLine");
        if (file.isEmpty() || line.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new OverlayEvidence(file.get(), line.getAsInt()));
    }

    // --- surfaces.json

    public List<SurfaceData> surfaces(byte[] json, String module, Consumer<String> problems) {
        JsonNode root = readTree(JSON, json, "JSON");
        Capped<SurfaceData> out = new Capped<>();
        Tally unknown = new Tally("surfaces of an unknown kind are ignored");
        Consumer<JsonNode> listed = s -> {
            Optional<String> kind = line(s, 100, "kind");
            if (kind.isPresent() && !SURFACE_KINDS.contains(kind.get())) {
                unknown.add(kind.get());
            } else {
                out.offer(surface(s, Optional.empty(), module));
            }
        };
        if (root.isArray()) {
            root.forEach(listed);
        } else {
            object(root).path("surfaces").forEach(listed);
            root.path("routes").forEach(s -> out.offer(surface(s, Optional.of("route"), module)));
            root.path("gqlFields").forEach(s -> out.offer(surface(s, Optional.of("gql-field"), module)));
            root.path("gqlTypes").forEach(s -> out.offer(surface(s, Optional.of("gql-type"), module)));
        }
        unknown.report(problems);
        return out.finish(problems, "surfaces", "without a kind, file, line or name");
    }

    private static Optional<SurfaceData> surface(JsonNode node, Optional<String> impliedKind, String module) {
        Optional<String> kind = impliedKind.or(() -> line(node, 100, "kind"));
        Optional<RepoPath> file = path(node, "file", "schemaFile", "source");
        OptionalInt line = positive(node, "line");
        if (!node.isObject() || kind.isEmpty() || file.isEmpty() || line.isEmpty()) {
            return Optional.empty();
        }
        Optional<String> name = line(node, Text.MAX_NAME_CHARS, "name");
        return switch (kind.get()) {
            case "route" -> route(node, name, module, file.get(), line.getAsInt());
            case "gql-field" -> gqlField(node, name, module, file.get(), line.getAsInt());
            default ->
                name.or(() -> line(node, Text.MAX_NAME_CHARS, "type"))
                        .map(n -> new SurfaceData(kind.get(), n, file.get(), line.getAsInt(), Optional.empty()));
        };
    }

    private static Optional<SurfaceData> route(
            JsonNode node, Optional<String> name, String module, RepoPath file, int line) {
        Optional<String> verb = line(node, 20, "verb", "method", "httpMethod").map(v -> v.toUpperCase(Locale.ROOT));
        Optional<String> path = line(node, Text.MAX_NAME_CHARS, "path", "route", "url");
        if (path.isEmpty() && name.isPresent()) {
            // "GET /api/x" or "/api/x"
            String[] parts = name.get().split(" ", 2);
            if (parts.length == 2 && !parts[0].startsWith("/")) {
                verb = verb.or(() -> Optional.of(parts[0].toUpperCase(Locale.ROOT)));
                path = Optional.of(parts[1].strip());
            } else {
                path = name;
            }
        }
        if (path.isEmpty()) {
            return Optional.empty();
        }
        String label = verb.map(v -> v + " ").orElse("") + path.get();
        return Optional.of(new SurfaceData(
                "route",
                label,
                file,
                line,
                Optional.of(new OverlaySurface.Route(module, verb, path.get(), file, line))));
    }

    private static Optional<SurfaceData> gqlField(
            JsonNode node, Optional<String> name, String module, RepoPath file, int line) {
        Optional<String> type = line(node, 200, "type", "parent", "parentType");
        Optional<String> field = line(node, 200, "field", "fieldName");
        if ((type.isEmpty() || field.isEmpty()) && name.isPresent()) {
            int dot = name.get().indexOf('.');
            if (dot > 0 && dot < name.get().length() - 1) {
                type = type.or(() -> Optional.of(name.get().substring(0, dot)));
                field = field.or(() -> Optional.of(name.get().substring(dot + 1)));
            }
        }
        if (type.isEmpty() || field.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new SurfaceData(
                "gql-field",
                type.get() + "." + field.get(),
                file,
                line,
                Optional.of(new OverlaySurface.GqlField(module, type.get(), field.get(), file, line))));
    }

    // --- deps.json

    public List<String> dependencies(byte[] json, Consumer<String> problems) {
        JsonNode root = readTree(JSON, json, "JSON");
        JsonNode deps = root.isArray() ? root : object(root).path("dependencies");
        if (!deps.isArray() && root.isObject()) {
            deps = root.path("deps");
        }
        Capped<String> out = new Capped<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode d : deps) {
            Optional<String> name = d.isString()
                    ? Optional.of(Text.cleanLine(d.stringValue(), MAX_MODULE_NAME))
                            .filter(s -> !s.isEmpty())
                    : line(d, MAX_MODULE_NAME, "module", "name");
            if (name.isEmpty() || seen.add(name.get())) {
                out.offer(name);
            }
        }
        return out.finish(problems, "dependencies", "without a module name");
    }

    // --- helpers

    /**
     * The first {@code file:line} in the text: a run of path characters ending in a dot and an extension of ASCII
     * letters and digits, a colon, and one to nine digits, with a line of at least 1. One pass over the text, each
     * character looked at a bounded number of times, so its time is linear whatever the input.
     */
    static Optional<OverlayEvidence> evidence(String text) {
        int runStart = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != ':') {
                if (!isPathChar(c)) {
                    runStart = i + 1;
                }
                continue;
            }
            Optional<OverlayEvidence> found = fileLineAt(text, runStart, i);
            if (found.isPresent()) {
                return found;
            }
            runStart = i + 1;
        }
        return Optional.empty();
    }

    /** The {@code file:line} whose path runs from {@code start} to the colon at {@code colon}, if it is one. */
    private static Optional<OverlayEvidence> fileLineAt(String text, int start, int colon) {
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
        try {
            return Optional.of(new OverlayEvidence(RepoPath.of(text.substring(start, colon)), line));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Characters a path of evidence may hold: anything but whitespace, colons, parentheses and brackets. */
    private static boolean isPathChar(char c) {
        return c != ' '
                && c != '\t'
                && c != '\n'
                && c != '\u000B'
                && c != '\f'
                && c != '\r'
                && c != ':'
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
     * Items of one kind nested in a file's entries (flags, evidence), bound per file as the entries are: past the
     * bound they are counted, not parsed, and the count is reported once.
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

    private Optional<String> note(JsonNode node, String... keys) {
        for (String k : keys) {
            JsonNode v = node.path(k);
            if (v.isString()) {
                String text = Text.clean(v.stringValue(), maxNoteChars);
                if (!text.isEmpty()) {
                    return Optional.of(text);
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<String> line(JsonNode node, int max, String... keys) {
        for (String k : keys) {
            JsonNode v = node.path(k);
            if (v.isString()) {
                String text = Text.cleanLine(v.stringValue(), max);
                if (!text.isEmpty()) {
                    return Optional.of(text);
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<RepoPath> path(JsonNode node, String... keys) {
        return line(node, Text.MAX_NAME_CHARS, keys).flatMap(p -> {
            try {
                return Optional.of(RepoPath.of(p));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        });
    }

    private static OptionalInt positive(JsonNode node, String... keys) {
        for (String k : keys) {
            JsonNode v = node.path(k);
            if (v.isIntegralNumber() && v.canConvertToInt() && v.intValue() >= 1) {
                return OptionalInt.of(v.intValue());
            }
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
