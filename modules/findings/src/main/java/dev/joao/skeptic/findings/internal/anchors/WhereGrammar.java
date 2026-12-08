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
    // A repeated group recurses once per repetition in java.util.regex, so a long list such as
    // "A.java:1,2,3,..." overflowed the stack. The token takes the first range, and MORE reads the rest in a loop
    private static final Pattern MORE = Pattern.compile("\\G\\s*+,\\s*+(" + RANGE + ")(?!\\w)");
    private static final Pattern URL = Pattern.compile("[a-z][a-z0-9+.-]*://\\S*", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOKEN = Pattern.compile(
            // A continuation such as ":20-24" after a location reuses its path
            "(?<![\\w./$@+~-]):(?<cont>" + RANGE + ")(?!\\w)"
                    + "|(?<path>[\\w$@+~-][\\w.$@+~/-]*)"
                    + "(?:"
                    + ":(?<lines>" + RANGE + ")(?!\\w)"
                    + "|\\s+lines?\\s+(?<words>" + RANGE + ")(?!\\w)"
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
        if (where.length() > WhereLocation.MAX_LENGTH) {
            return List.of();
        }
        String text = URL.matcher(where.replace("`", "")).replaceAll(" ");
        Map<String, List<LineRange>> byPath = new LinkedHashMap<>();
        Optional<List<LineRange>> last = Optional.empty();
        Matcher m = TOKEN.matcher(text).useTransparentBounds(true).useAnchoringBounds(false);
        while (m.find()) {
            String cont = m.group("cont");
            if (cont != null) {
                List<LineRange> more = new ArrayList<>();
                int end = rangeList(text, m, "cont", more);
                if (last.isPresent()) {
                    addAll(last.get(), more);
                }
                m.region(end, text.length());
                continue;
            }
            String raw = m.group("path");
            if (raw == null) {
                continue;
            }
            List<LineRange> lines = new ArrayList<>();
            String group = m.group("lines") != null ? "lines" : "words";
            boolean written = m.group(group) != null;
            int end = m.end();
            if (written) {
                end = rangeList(text, m, group, lines);
            } else if (m.group("gs") != null) {
                range(m.group("gs"), m.group("ge")).ifPresent(lines::add);
            }
            boolean hasLines = written || m.group("gs") != null;
            Optional<String> path = normalise(raw);
            boolean call = m.group("call") != null;
            m.region(end, text.length());
            if (path.isEmpty() || (!hasLines && (call || !looksLikeFile(path.get())))) {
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
            if (into.size() < WhereLocation.MAX_RANGES && !into.contains(r)) {
                into.add(r);
            }
        }
    }

    /**
     * Adds the range the token matched in {@code group}, then each {@code , range} that follows it, read one
     * at a time, and returns where the next token may start.
     */
    private static int rangeList(String text, Matcher token, String group, List<LineRange> out) {
        addAll(out, ranges(token.group(group)));
        int at = token.end(group);
        Matcher more = MORE.matcher(text).useTransparentBounds(true).region(at, text.length());
        while (more.find()) {
            addAll(out, ranges(more.group(1)));
            at = more.end();
        }
        return Math.max(at, token.end());
    }

    private static List<LineRange> ranges(String text) {
        Matcher m = ONE_RANGE.matcher(text);
        return m.matches() ? range(m.group(1), m.group(2)).stream().toList() : List.of();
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
}
