package dev.joao.skeptic.spike.s1;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Resolves Maven artefacts from maven_install.json to jar files in the Bazel repository cache.
 */
public class ClasspathResolver {

    private final Path mavenInstallJson;
    private final Path bazelCache;
    private final List<String> classpath = new ArrayList<>();
    private final List<String> missingJars = new ArrayList<>();
    private final Map<String, String> artefactToJar = new LinkedHashMap<>();

    public ClasspathResolver(Path mavenInstallJson, Path bazelCache) {
        this.mavenInstallJson = mavenInstallJson;
        this.bazelCache = bazelCache;
    }

    /**
     * Parses maven_install.json and builds the classpath.
     */
    public void resolve() throws IOException {
        String json = Files.readString(mavenInstallJson);
        Gson gson = new Gson();
        JsonObject root = gson.fromJson(json, JsonObject.class);

        JsonObject artifacts = root.getAsJsonObject("artifacts");
        if (artifacts == null) {
            throw new IllegalStateException("No 'artifacts' key found in maven_install.json");
        }

        for (String artefact : artifacts.keySet()) {
            JsonObject artefactData = artifacts.getAsJsonObject(artefact);
            JsonObject shasums = artefactData.getAsJsonObject("shasums");
            if (shasums == null || !shasums.has("jar")) {
                continue; // Skip artefacts without jar (e.g., pom-only)
            }

            String sha256 = shasums.get("jar").getAsString();
            Path jarPath = bazelCache.resolve(sha256).resolve("file");

            if (Files.exists(jarPath)) {
                classpath.add(jarPath.toString());
                artefactToJar.put(artefact, jarPath.toString());
            } else {
                missingJars.add(artefact + " (sha256: " + sha256 + ")");
            }
        }

        System.out.println("Classpath resolved: " + classpath.size() + " jars found");
        System.out.println("Missing jars: " + missingJars.size());
    }

    public String[] getClasspath() {
        return classpath.toArray(new String[0]);
    }

    public List<String> getMissingJars() {
        return Collections.unmodifiableList(missingJars);
    }

    public int getResolvedCount() {
        return classpath.size();
    }

    public int getMissingCount() {
        return missingJars.size();
    }

    public void reportMissing() {
        if (!missingJars.isEmpty()) {
            System.out.println("\nMissing jars:");
            for (String missing : missingJars) {
                System.out.println("  " + missing);
            }
        }
    }
}
