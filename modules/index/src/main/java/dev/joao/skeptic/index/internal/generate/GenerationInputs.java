package dev.joao.skeptic.index.internal.generate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The files javac's Immutables processor needs (S1): every {@code package-info.java}, the files that declare an
 * Immutables type or style (the seeds), and the files those import or name in their own package, two hops out.
 * Passing only the seeds makes the processor write attribute types it couldn't resolve without imports.
 *
 * @param files the processor's inputs, seeds first after the package-info files
 * @param seeds how many of them are seeds
 * @param styles annotation types that declare an Immutables style, compiled before processing
 */
public record GenerationInputs(List<Path> files, int seeds, List<Path> styles) {

    static final int HOPS = 2;

    private static final Pattern SEED =
            Pattern.compile("Value\\.(Immutable|Enclosing|Style)|@Immutable\\b|ImmutableStyle");
    private static final Pattern STYLE = Pattern.compile("@(?:Value\\.)?Style\\b");
    private static final Pattern ANNOTATION_TYPE = Pattern.compile("@interface\\s");
    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");
    private static final Pattern IMPORT = Pattern.compile("(?m)^\\s*import\\s+(?:static\\s+)?([\\w.]+)");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");

    public GenerationInputs {
        files = List.copyOf(files);
        styles = List.copyOf(styles);
    }

    public static GenerationInputs of(List<Path> sources) {
        Map<Path, String> texts = new HashMap<>();
        for (Path source : sources) {
            try {
                texts.put(source, Files.readString(source, StandardCharsets.UTF_8));
            } catch (java.nio.charset.MalformedInputException e) {
                // Not UTF-8: it can't be an Immutables input worth reading
                texts.put(source, "");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return of(sources, texts);
    }

    static GenerationInputs of(List<Path> sources, Map<Path, String> texts) {
        Map<String, Path> byFqn = new HashMap<>();
        Map<Path, String> packageOf = new HashMap<>();
        Map<String, List<Path>> byPackage = new HashMap<>();
        for (Path source : sources) {
            Matcher m = PACKAGE.matcher(texts.getOrDefault(source, ""));
            String pkg = m.find() ? m.group(1) : "";
            packageOf.put(source, pkg);
            byFqn.put(qualified(pkg, simpleName(source)), source);
            byPackage.computeIfAbsent(pkg, k -> new ArrayList<>()).add(source);
        }

        Set<Path> selected = new LinkedHashSet<>();
        List<Path> styles = new ArrayList<>();
        sources.stream()
                .filter(s -> s.getFileName().toString().equals("package-info.java"))
                .forEach(selected::add);
        Set<Path> frontier = new LinkedHashSet<>();
        for (Path source : sources) {
            String text = texts.getOrDefault(source, "");
            if (SEED.matcher(text).find()) {
                frontier.add(source);
                if (ANNOTATION_TYPE.matcher(text).find() && STYLE.matcher(text).find()) {
                    styles.add(source);
                }
            }
        }
        int seeds = frontier.size();
        selected.addAll(frontier);
        for (int hop = 0; hop < HOPS; hop++) {
            Set<Path> next = new LinkedHashSet<>();
            for (Path source : frontier) {
                String text = texts.getOrDefault(source, "");
                Matcher imports = IMPORT.matcher(text);
                while (imports.find()) {
                    String[] parts = imports.group(1).split("\\.");
                    for (int k = parts.length; k > 1; k--) {
                        Path hit = byFqn.get(String.join(".", Arrays.copyOf(parts, k)));
                        if (hit != null) {
                            next.add(hit);
                            break;
                        }
                    }
                }
                Set<String> identifiers = identifiers(text);
                for (Path same : byPackage.getOrDefault(packageOf.get(source), List.of())) {
                    if (identifiers.contains(simpleName(same))) {
                        next.add(same);
                    }
                }
            }
            next.removeAll(selected);
            selected.addAll(next);
            frontier = next;
        }
        return new GenerationInputs(new ArrayList<>(selected), seeds, styles);
    }

    private static Set<String> identifiers(String text) {
        Set<String> identifiers = new HashSet<>();
        Matcher m = IDENTIFIER.matcher(text);
        while (m.find()) {
            identifiers.add(m.group());
        }
        return identifiers;
    }

    private static String simpleName(Path source) {
        String name = source.getFileName().toString();
        return name.endsWith(".java") ? name.substring(0, name.length() - ".java".length()) : name;
    }

    private static String qualified(String pkg, String simple) {
        return pkg.isEmpty() ? simple : pkg + "." + simple;
    }
}
