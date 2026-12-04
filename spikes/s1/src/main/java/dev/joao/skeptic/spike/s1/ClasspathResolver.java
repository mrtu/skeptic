package dev.joao.skeptic.spike.s1;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * Resolves Maven artefacts from maven_install.json to jar files in the Bazel repository cache.
 * Creates .jar symlinks for JDT compatibility.
 */
public class ClasspathResolver {

    private final Path mavenInstallJson;
    private final Path bazelCache;
    private final Path classpathDir;
    private final List<String> classpath = new ArrayList<>();
    private final List<String> missingJars = new ArrayList<>();
    private final Map<String, String> artefactToJar = new LinkedHashMap<>();

    public ClasspathResolver(Path mavenInstallJson, Path bazelCache, Path outputDir) {
        this.mavenInstallJson = mavenInstallJson;
        this.bazelCache = bazelCache;
        this.classpathDir = outputDir.resolve("classpath");
    }

    /**
     * Parses maven_install.json and builds the classpath.
     * Creates .jar symlinks (or copies) for JDT compatibility.
     */
    public void resolve() throws IOException {
        // Create classpath directory
        Files.createDirectories(classpathDir);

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
            Path cacheFile = bazelCache.resolve(sha256).resolve("file");

            if (!Files.exists(cacheFile)) {
                missingJars.add(artefact + " (sha256: " + sha256 + ")");
                continue;
            }

            // Extract version from artefactData
            String version = artefactData.has("version") ? artefactData.get("version").getAsString() : "unknown";

            // Create .jar symlink with proper naming: group_artifact-version.jar
            // Replace colons and slashes with underscores for filesystem safety
            String jarName = artefact.replace(':', '_').replace('/', '_') + "-" + version + ".jar";
            Path jarLink = classpathDir.resolve(jarName);

            // Create symlink if it doesn't exist, or copy if symlink fails
            if (!Files.exists(jarLink)) {
                try {
                    Files.createSymbolicLink(jarLink, cacheFile);
                } catch (UnsupportedOperationException | IOException e) {
                    // Symlink failed, copy instead
                    Files.copy(cacheFile, jarLink, StandardCopyOption.REPLACE_EXISTING);
                }
            }

            classpath.add(jarLink.toString());
            artefactToJar.put(artefact, jarLink.toString());
        }

        System.out.println("Classpath resolved: " + classpath.size() + " jars with .jar extension");
        System.out.println("Missing jars: " + missingJars.size());
        System.out.println("Classpath directory: " + classpathDir);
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
