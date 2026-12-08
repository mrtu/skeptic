package dev.joao.skeptic.index.internal.classpath;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds the bind classpath from {@code maven_install.json} and the Bazel repository cache (DESIGN §9.2, S1). Each
 * artefact's jar is found in the cache by its sha256 at {@code <cache>/<sha256>/file}. JDT picks the archive format
 * from the file extension, so each one is linked into {@code linkDir} as {@code <group>_<artifact>-<version>.jar}.
 *
 * <p>{@code maven_install.json} comes from the commit being indexed, which a PR controls. A sha256 that isn't 64
 * hex digits is reported as missing and never used as a path, and link names keep only safe characters.
 */
public final class ClasspathBuilder {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern UNSAFE = Pattern.compile("[^A-Za-z0-9._-]");

    private final JsonMapper json = JsonMapper.builder().build();

    /** No {@code maven_install.json}: the JDK alone. */
    public static Classpath empty() {
        return new Classpath(List.of(), List.of(), 0);
    }

    public Classpath build(Path mavenInstallJson, Path bazelCache, Path linkDir) {
        JsonNode artifacts;
        try {
            artifacts = json.readTree(Files.readString(mavenInstallJson)).path("artifacts");
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + mavenInstallJson, e);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Malformed " + mavenInstallJson + ": " + e.getOriginalMessage(), e);
        }
        if (!artifacts.isObject()) {
            throw new IllegalArgumentException("No artifacts object in " + mavenInstallJson);
        }
        try {
            Files.createDirectories(linkDir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Path> jars = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        Set<String> linkNames = new HashSet<>();
        int withoutJar = 0;
        for (Map.Entry<String, JsonNode> entry : artifacts.properties()) {
            String artefact = entry.getKey();
            JsonNode data = entry.getValue();
            JsonNode sha = data.path("shasums").path("jar");
            if (!sha.isString()) {
                withoutJar++;
                continue;
            }
            String sha256 = sha.asString();
            Optional<Path> cached = cached(bazelCache, sha256);
            if (cached.isEmpty()) {
                missing.add(artefact + " (sha256 " + sha256 + ")");
                continue;
            }
            String version =
                    data.path("version").isString() ? data.path("version").asString() : "unknown";
            String linkName = uniqueName(
                    UNSAFE.matcher(artefact.replace(':', '_')).replaceAll("_") + "-"
                            + UNSAFE.matcher(version).replaceAll("_"),
                    linkNames);
            jars.add(link(cached.get(), linkDir.resolve(linkName + ".jar")));
        }
        return new Classpath(jars, missing, withoutJar);
    }

    /** The cache file for a sha256, when the sha is well-formed and the file exists. */
    public static Optional<Path> cached(Path bazelCache, String sha256) {
        if (!SHA256.matcher(sha256).matches()) {
            return Optional.empty();
        }
        Path file = bazelCache.resolve(sha256).resolve("file");
        return Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }

    /** Links {@code target} at {@code link}, replacing an earlier link, or copies it if links are not supported. */
    public static Path link(Path target, Path link) {
        try {
            Files.deleteIfExists(link);
            try {
                Files.createSymbolicLink(link, target.toAbsolutePath());
            } catch (UnsupportedOperationException | IOException e) {
                Files.copy(target, link);
            }
            return link;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot link " + link, e);
        }
    }

    private static String uniqueName(String name, Set<String> taken) {
        String candidate = name;
        for (int i = 2; !taken.add(candidate); i++) {
            candidate = name + "-" + i;
        }
        return candidate;
    }
}
