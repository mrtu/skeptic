package dev.joao.skeptic.index.internal.classpath;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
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
 * hex digits is reported as missing and never used as a path, and link names keep only safe characters. The work is
 * bounded whatever the file holds: each jar is linked once however many artefacts name its sha, at most
 * {@link #MAX_JARS} jars are linked and {@link #MAX_MISSING} missing artefacts listed, and a link name longer than
 * {@link #MAX_NAME} characters is cut and given a hash suffix, within the file system's 255-byte limit.
 */
public final class ClasspathBuilder {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern UNSAFE = Pattern.compile("[^A-Za-z0-9._-]");

    /** The most jars one classpath links. Netspring's {@code maven_install.json} has a few thousand. */
    public static final int MAX_JARS = 20_000;

    /** The most missing artefacts listed. The rest are counted. */
    public static final int MAX_MISSING = 1_000;

    /** The longest link name kept as it is, without {@code .jar}. */
    public static final int MAX_NAME = 200;

    private final JsonMapper json = JsonMapper.builder().build();
    private final int maxJars;
    private final int maxMissing;

    public ClasspathBuilder() {
        this(MAX_JARS, MAX_MISSING);
    }

    ClasspathBuilder(int maxJars, int maxMissing) {
        this.maxJars = maxJars;
        this.maxMissing = maxMissing;
    }

    /** No {@code maven_install.json}: the JDK alone. */
    public static Classpath empty() {
        return new Classpath(List.of(), List.of(), 0, 0);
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
        Set<String> linkedShas = new HashSet<>();
        int withoutJar = 0;
        int moreMissing = 0;
        int overLimit = 0;
        for (Map.Entry<String, JsonNode> entry : artifacts.properties()) {
            String artefact = entry.getKey();
            JsonNode data = entry.getValue();
            JsonNode sha = data.path("shasums").path("jar");
            if (!sha.isString()) {
                withoutJar++;
                continue;
            }
            String sha256 = sha.asString();
            if (linkedShas.contains(sha256)) {
                continue;
            }
            Optional<Path> cached = cached(bazelCache, sha256);
            if (cached.isEmpty()) {
                if (missing.size() < maxMissing) {
                    missing.add(artefact + " (sha256 " + sha256 + ")");
                } else {
                    moreMissing++;
                }
                continue;
            }
            if (jars.size() >= maxJars) {
                overLimit++;
                continue;
            }
            linkedShas.add(sha256);
            String version =
                    data.path("version").isString() ? data.path("version").asString() : "unknown";
            String linkName = uniqueName(
                    shorten(UNSAFE.matcher(artefact.replace(':', '_')).replaceAll("_") + "-"
                            + UNSAFE.matcher(version).replaceAll("_")),
                    linkNames);
            jars.add(link(cached.get(), linkDir.resolve(linkName + ".jar")));
        }
        if (moreMissing > 0) {
            missing.add("and " + moreMissing + " more");
        }
        return new Classpath(jars, missing, withoutJar, overLimit);
    }

    /** A safe name cut to {@link #MAX_NAME} characters, with a hash of the whole name so cut names stay apart. */
    static String shorten(String name) {
        if (name.length() <= MAX_NAME) {
            return name;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(name.getBytes(StandardCharsets.UTF_8));
            String suffix = HexFormat.of().formatHex(digest, 0, 8);
            return name.substring(0, MAX_NAME - suffix.length() - 1) + "-" + suffix;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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

    /** {@code name}, or {@code name-2}, {@code name-3} and so on. Few names collide, since each sha links once. */
    private static String uniqueName(String name, Set<String> taken) {
        String candidate = name;
        for (int i = 2; !taken.add(candidate); i++) {
            candidate = name + "-" + i;
        }
        return candidate;
    }
}
