package dev.joao.skeptic.core.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@code contracts/code-ref-vectors.json}, read with a small JSON reader since {@code core} has no JSON library. Each
 * entry's strings have their {@code repeat} markers expanded, as the file's description says.
 */
final class CodeRefVectors {

    record Valid(String name, String text, Map<String, Object> ref, CodeRef.Anchoring anchoring) {}

    record Invalid(String name, String text) {}

    record Unbuildable(String name, Map<String, Object> ref) {}

    private static final Map<String, Object> DOC = load();

    private CodeRefVectors() {}

    static List<Valid> valid() {
        List<Valid> out = new ArrayList<>();
        for (Map<String, Object> e : entries("valid")) {
            List<Map<String, Object>> repeats = repeats(e);
            out.add(new Valid(
                    (String) e.get("name"),
                    expand((String) e.get("text"), repeats),
                    expandAll(map(e.get("ref")), repeats),
                    CodeRef.Anchoring.valueOf((String) e.get("anchoring"))));
        }
        return out;
    }

    static List<Invalid> invalid() {
        List<Invalid> out = new ArrayList<>();
        for (Map<String, Object> e : entries("invalid")) {
            out.add(new Invalid((String) e.get("name"), expand((String) e.get("text"), repeats(e))));
        }
        return out;
    }

    static List<Unbuildable> unbuildable() {
        List<Unbuildable> out = new ArrayList<>();
        for (Map<String, Object> e : entries("unbuildable")) {
            out.add(new Unbuildable((String) e.get("name"), expandAll(map(e.get("ref")), repeats(e))));
        }
        return out;
    }

    /** A ref from the file's JSON shape: {@code commit}, {@code side}, and optional fields. */
    static CodeRef build(Map<String, Object> ref) {
        Optional<LineRange> lines = Optional.ofNullable(ref.get("lines"))
                .map(CodeRefVectors::map)
                .map(l -> LineRange.of(((Long) l.get("start")).intValue(), ((Long) l.get("end")).intValue()));
        return new CodeRef(
                CommitSha.of((String) ref.get("commit")),
                Side.valueOf((String) ref.get("side")),
                string(ref, "path").map(RepoPath::of),
                lines,
                string(ref, "symbol").map(SymbolId::of),
                string(ref, "callee").map(SymbolId::of));
    }

    private static Optional<String> string(Map<String, Object> ref, String key) {
        return Optional.ofNullable((String) ref.get(key));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> entries(String key) {
        return (List<Map<String, Object>>) DOC.get(key);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> repeats(Map<String, Object> entry) {
        Object r = entry.get("repeat");
        return r == null ? List.of() : (List<Map<String, Object>>) r;
    }

    private static String expand(String s, List<Map<String, Object>> repeats) {
        String out = s;
        for (Map<String, Object> r : repeats) {
            String unit = (String) r.get("unit");
            int times = ((Long) r.get("times")).intValue();
            out = out.replace((String) r.get("marker"), unit.repeat(times));
        }
        return out;
    }

    private static Map<String, Object> expandAll(Map<String, Object> ref, List<Map<String, Object>> repeats) {
        Map<String, Object> out = new LinkedHashMap<>();
        ref.forEach((k, v) -> out.put(k, v instanceof String s ? expand(s, repeats) : v));
        return out;
    }

    private static Map<String, Object> load() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isRegularFile(dir.resolve("contracts/code-ref-vectors.json"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("contracts/code-ref-vectors.json not found above the working directory");
        }
        try {
            String json = Files.readString(dir.resolve("contracts/code-ref-vectors.json"), StandardCharsets.UTF_8);
            return map(new Reader(json).document());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Enough JSON for the vectors: objects, arrays, strings with escapes, integers, booleans and null. */
    private static final class Reader {
        /** A JSON null, left out of objects. */
        private static final Object NULL = new Object();

        private final String s;
        private int i;

        Reader(String s) {
            this.s = s;
        }

        Object document() {
            Object v = value();
            space();
            if (i != s.length()) {
                throw error("trailing text");
            }
            return v;
        }

        private Object value() {
            space();
            char c = s.charAt(i);
            return switch (c) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", NULL);
                default -> number();
            };
        }

        private Map<String, Object> object() {
            Map<String, Object> out = new LinkedHashMap<>();
            i++;
            space();
            if (s.charAt(i) == '}') {
                i++;
                return out;
            }
            while (true) {
                space();
                String key = string();
                space();
                expect(':');
                Object v = value();
                if (v != NULL) {
                    out.put(key, v);
                }
                space();
                if (s.charAt(i) == ',') {
                    i++;
                } else {
                    expect('}');
                    return out;
                }
            }
        }

        private List<Object> array() {
            List<Object> out = new ArrayList<>();
            i++;
            space();
            if (s.charAt(i) == ']') {
                i++;
                return out;
            }
            while (true) {
                out.add(value());
                space();
                if (s.charAt(i) == ',') {
                    i++;
                } else {
                    expect(']');
                    return out;
                }
            }
        }

        private String string() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return out.toString();
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                char e = s.charAt(i++);
                switch (e) {
                    case '"', '\\', '/' -> out.append(e);
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        out.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                    }
                    default -> throw error("bad escape");
                }
            }
        }

        private Long number() {
            int start = i;
            if (s.charAt(i) == '-') {
                i++;
            }
            while (i < s.length() && Character.isDigit(s.charAt(i))) {
                i++;
            }
            if (start == i) {
                throw error("unexpected character");
            }
            return Long.parseLong(s.substring(start, i));
        }

        private Object literal(String word, Object v) {
            if (!s.startsWith(word, i)) {
                throw error("unexpected literal");
            }
            i += word.length();
            return v;
        }

        private void expect(char c) {
            if (s.charAt(i) != c) {
                throw error("expected " + c);
            }
            i++;
        }

        private void space() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        private IllegalStateException error(String what) {
            return new IllegalStateException(what + " at " + i + " of code-ref-vectors.json");
        }
    }
}
