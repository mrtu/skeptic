package dev.joao.skeptic.findings.internal.anchors;

import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.findings.anchors.WhereLocation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses a {@code Where} field into locations. See {@link WhereLocation#parse}. */
public final class WhereGrammar {
    private static final String RANGE = "\\d++(?:\\s*+[-–]\\s*+\\d++)?+";
    private static final String RANGES = RANGE + "(?:\\s*,\\s*" + RANGE + ")*";
    private static final Pattern URL = Pattern.compile("[a-z][a-z0-9+.-]*://\\S*", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOKEN = Pattern.compile(
            // A continuation such as ":20-24" after a location reuses its path
            "(?<![\\w./$@+~-]):(?<cont>" + RANGES + ")(?!\\w)"
                    + "|(?<path>[\\w$@+~-][\\w.$@+~/-]*)"
                    + "(?:"
                    + ":(?<lines>" + RANGES + ")(?!\\w)"
                    + "|\\s+lines?\\s+(?<words>" + RANGES + ")(?!\\w)"
                    + "|#L(?<gs>\\d+)(?:-L(?<ge>\\d+))?"
                    + ")?"
                    + "(?<call>\\()?");
    private static final Pattern ONE_RANGE = Pattern.compile("(\\d+)(?:\\s*[-–]\\s*(\\d+))?");
    private static final Pattern EXTENSION = Pattern.compile("\\.([a-z][a-z0-9]*)$");

    /** Extensions a whole-file location may have when it has no {@code /}. Prose words never match these. */
    private static final Set<String> EXTENSIONS = Set.of(
            "java",
            "kt",
            "kts",
            "scala",
            "groovy",
            "gradle",
            "ts",
            "tsx",
            "js",
            "jsx",
            "mjs",
            "cjs",
            "py",
            "go",
            "rs",
            "rb",
            "sh",
            "bash",
            "zsh",
            "sql",
            "yaml",
            "yml",
            "json",
            "jsonnet",
            "libsonnet",
            "tsonnet",
            "tsmod",
            "tf",
            "tfvars",
            "hcl",
            "properties",
            "xml",
            "html",
            "css",
            "scss",
            "less",
            "md",
            "txt",
            "csv",
            "toml",
            "ini",
            "conf",
            "cfg",
            "proto",
            "graphql",
            "graphqls",
            "gql",
            "bzl",
            "bazel",
            "bazelrc",
            "lock",
            "j2",
            "tpl",
            "mustache",
            "svg",
            "env");

    /** Extension-less names that are files. */
    private static final Set<String> NAMES =
            Set.of("BUILD", "WORKSPACE", "MODULE", "Dockerfile", "Makefile", "Jenkinsfile", "CODEOWNERS", "OWNERS");

    private WhereGrammar() {}

    public static List<WhereLocation> parse(String where) {
        String text = URL.matcher(where.replace("`", "")).replaceAll(" ");
        Map<String, List<LineRange>> byPath = new LinkedHashMap<>();
        Optional<List<LineRange>> last = Optional.empty();
        Matcher m = TOKEN.matcher(text);
        while (m.find()) {
            String cont = m.group("cont");
            if (cont != null) {
                if (last.isPresent()) {
                    addAll(last.get(), ranges(cont));
                }
                continue;
            }
            String raw = m.group("path");
            if (raw == null) {
                continue;
            }
            List<LineRange> lines = new ArrayList<>();
            String written = firstNonNull(m.group("lines"), m.group("words"));
            if (written != null) {
                lines.addAll(ranges(written));
            } else if (m.group("gs") != null) {
                range(m.group("gs"), m.group("ge")).ifPresent(lines::add);
            }
            boolean hasLines = written != null || m.group("gs") != null;
            Optional<String> path = normalise(raw);
            if (path.isEmpty() || (!hasLines && (m.group("call") != null || !looksLikeFile(path.get())))) {
                continue;
            }
            List<LineRange> known = byPath.computeIfAbsent(path.get(), unused -> new ArrayList<>());
            addAll(known, lines);
            last = Optional.of(known);
        }
        return byPath.entrySet().stream()
                .map(e -> new WhereLocation(e.getKey(), e.getValue()))
                .toList();
    }

    private static void addAll(List<LineRange> into, List<LineRange> ranges) {
        for (LineRange r : ranges) {
            if (!into.contains(r)) {
                into.add(r);
            }
        }
    }

    private static List<LineRange> ranges(String text) {
        List<LineRange> out = new ArrayList<>();
        Matcher m = ONE_RANGE.matcher(text);
        while (m.find()) {
            range(m.group(1), m.group(2)).ifPresent(out::add);
        }
        return out;
    }

    private static Optional<LineRange> range(String start, String end) {
        try {
            int s = Integer.parseInt(start);
            int e = end == null ? s : Integer.parseInt(end);
            if (s < 1 || e < s) {
                return Optional.empty();
            }
            return Optional.of(LineRange.of(s, e));
        } catch (NumberFormatException tooBig) {
            return Optional.empty();
        }
    }

    /** Drops sentence punctuation and a leading {@code ./}, and refuses what can't be a repo path. */
    private static Optional<String> normalise(String raw) {
        String p = raw;
        while (p.endsWith(".") || p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        if (p.isEmpty() || p.chars().allMatch(c -> Character.isDigit(c) || c == '.')) {
            return Optional.empty();
        }
        try {
            return Optional.of(RepoPath.of(p).value());
        } catch (IllegalArgumentException notAPath) {
            return Optional.empty();
        }
    }

    private static boolean looksLikeFile(String path) {
        if (path.contains("/")) {
            return true;
        }
        if (NAMES.contains(path)) {
            return true;
        }
        Matcher ext = EXTENSION.matcher(path);
        return ext.find() && EXTENSIONS.contains(ext.group(1));
    }

    private static @org.jspecify.annotations.Nullable String firstNonNull(
            @org.jspecify.annotations.Nullable String a, @org.jspecify.annotations.Nullable String b) {
        return a != null ? a : b;
    }
}
