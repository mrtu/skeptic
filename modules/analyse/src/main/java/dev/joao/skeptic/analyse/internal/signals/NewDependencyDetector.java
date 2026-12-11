package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code new-dependency}: something third-party the head depends on that the merge-base does not:
 *
 * <ul>
 *   <li>a Maven artefact ({@code group:artifact}, any version) in a lock file such as {@code maven_install.json}
 *   <li>a third-party Bazel label ({@code @maven//:...}, the rules' {@code externalLabelPrefixes}) or a Maven
 *       coordinate on an added line of a build file, new to that file
 *   <li>a package in a {@code package.json}'s dependency sections
 * </ul>
 *
 * A version change is not new. Diff only.
 */
public final class NewDependencyDetector implements SignalDetector {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final Pattern LITERAL = Pattern.compile("\"([^\"\\\\\\n]{1,300})\"");
    private static final Pattern COORDINATE =
            Pattern.compile("([A-Za-z0-9_.\\-]+):([A-Za-z0-9_.\\-]+)(:[^:\\s\"]+){1,4}");
    private static final int MAX_LOCATED = 100;
    private static final int MAX_LINE = 4096;
    private static final List<String> PACKAGE_SECTIONS =
            List.of("dependencies", "devDependencies", "peerDependencies", "optionalDependencies");

    @Override
    public String kind() {
        return SignalKinds.NEW_DEPENDENCY;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.NONE;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        Sources sources = new Sources(context.git(), notes);
        for (FileDiff file : context.diff().files()) {
            Optional<RepoPath> head = file.headPath();
            if (head.isEmpty() || file.hunks().isEmpty() || notes.full()) {
                continue;
            }
            RepoPath path = head.get();
            boolean lock = context.rules().isMavenLockFile(path);
            boolean build = context.rules().isBuildFile(path);
            boolean pkg = context.rules().isPackageFile(path);
            if (!lock && !build && !pkg) {
                continue;
            }
            Optional<String> headText = sources.read(context.head().commit(), path);
            Optional<String> baseText = file.basePath().isEmpty()
                    ? Optional.of("")
                    : sources.read(context.base().commit(), file.basePath().get());
            if (headText.isEmpty() || baseText.isEmpty()) {
                notes.add("dependencies not compared: " + Quote.of(path.value()));
                continue;
            }
            Map<String, Integer> added;
            if (lock || pkg) {
                Optional<Set<String>> after =
                        lock ? lockArtifacts(headText.get(), notes, path) : packages(headText.get(), notes, path);
                Optional<Set<String>> before =
                        lock ? lockArtifacts(baseText.get(), notes, path) : packages(baseText.get(), notes, path);
                if (after.isEmpty() || before.isEmpty()) {
                    continue;
                }
                Set<String> fresh = new LinkedHashSet<>(after.get());
                fresh.removeAll(before.get());
                added = located(headText.get(), fresh, name -> lock ? "\"" + name : "\"" + name + "\"");
            } else {
                added = buildDependencies(HeadLines.of(file), baseText.get(), context);
            }
            for (Map.Entry<String, Integer> dependency : added.entrySet()) {
                notes.add(context.signal(
                        kind(),
                        Optional.empty(),
                        head,
                        dependency.getValue() > 0 ? OptionalInt.of(dependency.getValue()) : OptionalInt.empty(),
                        "new dependency " + Quote.of(dependency.getKey())
                                + ": check that it is needed, maintained and licensed for use"));
            }
        }
        return notes.detection();
    }

    /**
     * Each name with the line its needle first occurs on in the text, 0 when it does not occur. Only the first
     * {@link #MAX_LOCATED} are looked for, so a lock file rewritten whole costs bounded time.
     */
    private static Map<String, Integer> located(String text, Set<String> names, Function<String, String> needle) {
        int[] starts = lineStarts(text);
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String name : names) {
            int line = 0;
            if (out.size() < MAX_LOCATED) {
                int at = text.indexOf(needle.apply(name));
                if (at >= 0) {
                    int idx = Arrays.binarySearch(starts, at);
                    line = idx >= 0 ? idx + 1 : -idx - 1;
                }
            }
            out.put(name, line);
        }
        return out;
    }

    private static int[] lineStarts(String text) {
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                starts.add(i + 1);
            }
        }
        return starts.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The {@code group:artifact} of every artefact of a Maven lock file. */
    static Optional<Set<String>> lockArtifacts(String text, Notes notes, RepoPath path) {
        Set<String> out = new LinkedHashSet<>();
        if (text.isEmpty()) {
            return Optional.of(out);
        }
        Optional<JsonNode> root = json(text, notes, path);
        if (root.isEmpty()) {
            return Optional.empty();
        }
        Set<String> names = new LinkedHashSet<>();
        JsonNode artifacts = root.get().path("artifacts");
        if (artifacts.isObject()) {
            names.addAll(artifacts.propertyNames());
        }
        for (JsonNode dependency : root.get().path("dependency_tree").path("dependencies")) {
            if (dependency.path("coord").isString()) {
                names.add(dependency.path("coord").asString());
            }
        }
        for (String name : names) {
            String[] parts = name.split(":", -1);
            if (parts.length >= 2) {
                out.add(parts[0] + ":" + parts[1]);
            }
        }
        return Optional.of(out);
    }

    /** The packages of a {@code package.json}'s dependency sections, empty when it is not JSON. */
    static Optional<Set<String>> packages(String text, Notes notes, RepoPath path) {
        Set<String> out = new LinkedHashSet<>();
        if (text.isEmpty()) {
            return Optional.of(out);
        }
        Optional<JsonNode> root = json(text, notes, path);
        if (root.isEmpty()) {
            return Optional.empty();
        }
        for (String section : PACKAGE_SECTIONS) {
            JsonNode deps = root.get().path(section);
            if (deps.isObject()) {
                out.addAll(deps.propertyNames());
            }
        }
        return Optional.of(out);
    }

    /** Third-party labels and Maven coordinates on added lines of a build file that its base text does not name. */
    private static Map<String, Integer> buildDependencies(HeadLines lines, String base, SignalContext context) {
        Set<String> before = new HashSet<>();
        for (String line : base.split("\n", -1)) {
            before.addAll(buildNames(line, context));
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> line : lines.added().entrySet()) {
            for (String name : buildNames(line.getValue(), context)) {
                if (!before.contains(name)) {
                    out.putIfAbsent(name, line.getKey());
                }
            }
        }
        return out;
    }

    /** The third-party labels, and the {@code group:artifact} of the Maven coordinates, in a line's string literals. */
    private static List<String> buildNames(String line, SignalContext context) {
        if (line.length() > MAX_LINE || line.indexOf('"') < 0) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        Matcher m = LITERAL.matcher(line);
        while (m.find()) {
            String literal = m.group(1);
            if (context.rules().externalLabelPrefixes().stream().anyMatch(literal::startsWith)) {
                out.add(literal);
                continue;
            }
            Matcher c = COORDINATE.matcher(literal);
            if (c.matches()) {
                out.add(c.group(1) + ":" + c.group(2));
            }
        }
        return out;
    }

    private static Optional<JsonNode> json(String text, Notes notes, RepoPath path) {
        try {
            return Optional.of(MAPPER.readTree(text));
        } catch (JacksonException e) {
            notes.add("not valid JSON, not compared: " + Quote.of(path.value()));
            return Optional.empty();
        }
    }
}
