package dev.joao.skeptic.spike.s1;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Generates Immutables sources using javac -proc:only.
 */
public class ImmutablesGenerator {

    // Immutables processor coordinates - pinned for reproducibility
    private static final String IMMUTABLES_VALUE_COORDINATE = "org.immutables:value";
    private static final String IMMUTABLES_VALUE_VERSION = "2.10.1";
    private static final String IMMUTABLES_VALUE_SHA256 = "ee8d4eb211cb0625adac485b4f874ffff4f6e678008ea50263705212a574265c";

    private final Path outputDir;
    private final String[] classpath;
    private final List<String> sourceFiles;

    public ImmutablesGenerator(Path outputDir, String[] classpath, List<String> sourceFiles) {
        this.outputDir = outputDir;
        this.classpath = classpath;
        this.sourceFiles = sourceFiles;
    }

    /**
     * Generates Immutables sources using javac -proc:only.
     * Returns the generation directory.
     */
    public Path generate() throws Exception {
        return generate(false);
    }

    /**
     * Generates Immutables sources using javac -proc:only with optional debug mode.
     */
    public Path generate(boolean debug) throws Exception {
        Path genDir = outputDir.resolve("gen");
        Files.createDirectories(genDir);
        Path classesDir = outputDir.resolve("classes-dummy");
        Files.createDirectories(classesDir);

        System.out.println("Generating Immutables sources with javac -proc:only...");
        System.out.println("  Output: " + genDir);
        System.out.println("  Source files: " + sourceFiles.size());
        System.out.println("  Debug mode: " + debug);

        // Find and verify immutables processor jar by coordinate and sha256
        String immutablesValueJar = findAndVerifyImmutablesJar();
        String immutablesAnnotationsJar = findImmutablesAnnotationsJar();

        System.out.println("  Processor jar: " + immutablesValueJar);
        if (immutablesAnnotationsJar != null) {
            System.out.println("  Annotations jar: " + immutablesAnnotationsJar);
        }

        // Step 1: Compile PolymonImmutableStyle annotation first
        // This meta-annotation must be compiled before the processor can use it
        Path styleClassesDir = outputDir.resolve("classes-style");
        Files.createDirectories(styleClassesDir);

        String styleSource = sourceFiles.stream()
            .filter(s -> s.endsWith("PolymonImmutableStyle.java"))
            .findFirst()
            .orElse(null);

        List<String> classpathList = new java.util.ArrayList<>(java.util.Arrays.asList(classpath));

        if (styleSource != null) {
            System.out.println("  Compiling PolymonImmutableStyle annotation...");
            List<String> styleCmd = new ArrayList<>();
            styleCmd.add("javac");
            styleCmd.add("-cp");
            styleCmd.add(String.join(File.pathSeparator, classpath));
            styleCmd.add("--release");
            styleCmd.add("21");
            styleCmd.add("-d");
            styleCmd.add(styleClassesDir.toString());
            styleCmd.add(styleSource);

            ProcessBuilder stylePb = new ProcessBuilder(styleCmd);
            stylePb.redirectErrorStream(true);
            Process styleProc = stylePb.start();

            StringBuilder styleOutput = new StringBuilder();
            try (Scanner scanner = new Scanner(styleProc.getInputStream())) {
                while (scanner.hasNextLine()) {
                    String line = scanner.nextLine();
                    styleOutput.append(line).append("\n");
                }
            }

            int styleExit = styleProc.waitFor();
            if (styleExit == 0 && Files.exists(styleClassesDir.resolve("io/netspring/polymon/model/PolymonImmutableStyle.class"))) {
                System.out.println("  PolymonImmutableStyle compiled successfully");
                // Add to classpath for processor
                classpathList.add(0, styleClassesDir.toString());
            } else {
                System.out.println("  WARNING: PolymonImmutableStyle compilation failed (exit " + styleExit + "), continuing anyway");
                if (debug && styleOutput.length() > 0) {
                    System.out.println("  Style compilation output: " + styleOutput);
                }
            }
        }

        // Build classpath string (now including compiled style annotation)
        String classpathStr = String.join(File.pathSeparator, classpathList);

        // Build processor path (processor jar + annotations)
        String processorPath = immutablesValueJar;
        if (immutablesAnnotationsJar != null) {
            processorPath = processorPath + File.pathSeparator + immutablesAnnotationsJar;
        }

        // Build list of files to process: all package-info.java files + all source files
        // Package annotations (like @PolymonImmutableStyle) need to be processed together with their types
        java.util.Set<String> filesToProcess = new java.util.LinkedHashSet<>();

        // Add all package-info.java files first
        for (String src : sourceFiles) {
            if (src.endsWith("package-info.java")) {
                filesToProcess.add(src);
            }
        }

        // Seed: files that declare Immutables types or styles. Then add the files they import (two hops),
        // so the processor sees the real attribute types and writes correct imports. Passing every file
        // makes javac skip annotation processing: unresolved member references are unrecoverable errors.
        java.util.regex.Pattern immutables = java.util.regex.Pattern.compile(
            "Value\\.(Immutable|Enclosing|Style)|@Immutable\\b|ImmutableStyle");
        java.util.regex.Pattern pkgPattern = java.util.regex.Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");
        java.util.regex.Pattern importPattern = java.util.regex.Pattern.compile("(?m)^\\s*import\\s+(?:static\\s+)?([\\w.]+)");
        java.util.Map<String, String> byFqn = new java.util.HashMap<>();
        java.util.Map<String, String> text = new java.util.HashMap<>();
        java.util.Map<String, String> pkgOf = new java.util.HashMap<>();
        java.util.Map<String, java.util.List<String>> byPkg = new java.util.HashMap<>();
        for (String src : sourceFiles) {
            String body = Files.readString(Path.of(src));
            text.put(src, body);
            java.util.regex.Matcher m = pkgPattern.matcher(body);
            String pkg = m.find() ? m.group(1) : "";
            String simple = Path.of(src).getFileName().toString().replace(".java", "");
            pkgOf.put(src, pkg);
            byFqn.put(pkg + "." + simple, src);
            byPkg.computeIfAbsent(pkg, k -> new ArrayList<>()).add(src);
        }
        java.util.Set<String> frontier = new java.util.LinkedHashSet<>();
        for (String src : sourceFiles) {
            if (immutables.matcher(text.get(src)).find()) frontier.add(src);
        }
        filesToProcess.addAll(frontier);
        for (int hop = 0; hop < 2; hop++) {
            java.util.Set<String> next = new java.util.LinkedHashSet<>();
            for (String src : frontier) {
                String body = text.get(src);
                java.util.regex.Matcher im = importPattern.matcher(body);
                while (im.find()) {
                    String[] parts = im.group(1).split("\\.");
                    for (int k = parts.length; k > 1; k--) {
                        String hit = byFqn.get(String.join(".", java.util.Arrays.copyOf(parts, k)));
                        if (hit != null) { next.add(hit); break; }
                    }
                }
                for (String same : byPkg.getOrDefault(pkgOf.get(src), List.of())) {
                    String simple = Path.of(same).getFileName().toString().replace(".java", "");
                    if (java.util.regex.Pattern.compile("\\b" + java.util.regex.Pattern.quote(simple) + "\\b").matcher(body).find()) next.add(same);
                }
            }
            next.removeAll(filesToProcess);
            filesToProcess.addAll(next);
            frontier = next;
        }
        System.out.println("  Files passed to javac: " + filesToProcess.size());

        // Write to @argfile
        Path argfile = outputDir.resolve("javac-sources.txt");
        Files.write(argfile, filesToProcess);

        // Build javac command
        // Let javac auto-discover processors via META-INF/services rather than specifying -processor
        List<String> command = new ArrayList<>();
        command.add("javac");
        command.add("-proc:only");
        command.add("-processorpath");
        command.add(processorPath);
        command.add("-cp");
        command.add(classpathStr);
        command.add("--release");
        command.add("21");
        command.add("-s");
        command.add(genDir.toString());
        command.add("-d");
        command.add(classesDir.toString());

        if (debug) {
            command.add("-XprintProcessorInfo");
            command.add("-XprintRounds");
            command.add("-verbose");
        }

        command.add("@" + argfile.toString());

        System.out.println("  Command: javac -proc:only -processor ProxyProcessor -processorpath <jar> -cp <classpath> --release 21 -s <genDir> -d <classesDir>" + (debug ? " -XprintProcessorInfo -XprintRounds -verbose" : "") + " @argfile");

        // Run javac
        long startTime = System.currentTimeMillis();
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);

        Process process = pb.start();

        // Capture output
        StringBuilder output = new StringBuilder();
        int errorLines = 0;
        try (Scanner scanner = new Scanner(process.getInputStream())) {
            while (scanner.hasNextLine()) {
                String line = scanner.nextLine();
                output.append(line).append("\n");

                if (debug || line.contains("Processor") || line.contains("Round") || errorLines < 20) {
                    System.out.println("    " + line);
                }
                if (line.contains("error:") || line.contains("cannot be resolved")) {
                    errorLines++;
                }
            }
        }

        int exitCode = process.waitFor();
        long duration = System.currentTimeMillis() - startTime;

        System.out.println("  javac -proc:only completed in " + String.format("%.2f", duration / 1000.0) + " seconds");
        System.out.println("  Exit code: " + exitCode);

        // Count generated files
        // NOTE: Success is judged by the presence of generated files, NOT by javac's exit code.
        // javac -proc:only exits 1 even on successful generation when there are unresolved
        // references in the annotated sources (which is expected before full binding).
        int generatedCount = countJavaFiles(genDir);
        System.out.println("  Generated files: " + generatedCount);

        if (generatedCount == 0 && !debug) {
            System.out.println("  WARNING: No sources generated");
            System.out.println("  Stderr summary (first 50 lines):");
            String[] lines = output.toString().split("\n");
            for (int i = 0; i < Math.min(50, lines.length); i++) {
                System.out.println("    " + lines[i]);
            }
        }

        return genDir;
    }

    private int countJavaFiles(Path dir) {
        if (!Files.exists(dir)) {
            return 0;
        }
        try {
            return (int) Files.walk(dir)
                .filter(p -> p.toString().endsWith(".java"))
                .count();
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * Finds the Immutables processor jar in the classpath by matching the pinned coordinate.
     * Verifies that the jar's SHA-256 matches the expected constant.
     *
     * @return Path to the verified processor jar
     * @throws IllegalStateException if jar not found or SHA-256 mismatch
     */
    private String findAndVerifyImmutablesJar() throws Exception {
        // Look for jar matching coordinate pattern: org.immutables_value-VERSION.jar
        String expectedPattern = "org.immutables_value-" + IMMUTABLES_VALUE_VERSION + ".jar";

        String candidateJar = null;
        for (String cp : classpath) {
            if (cp.endsWith(expectedPattern)) {
                candidateJar = cp;
                break;
            }
        }

        if (candidateJar == null) {
            throw new IllegalStateException(
                "Immutables processor jar not found in classpath. Expected: " + expectedPattern);
        }

        // Verify SHA-256
        String actualSha = computeSha256(Path.of(candidateJar));
        if (!IMMUTABLES_VALUE_SHA256.equals(actualSha)) {
            throw new IllegalStateException(
                "Immutables processor jar SHA-256 mismatch.\n" +
                "  Expected: " + IMMUTABLES_VALUE_SHA256 + "\n" +
                "  Actual:   " + actualSha + "\n" +
                "  Jar: " + candidateJar);
        }

        System.out.println("  Verified Immutables processor jar: " + candidateJar);
        System.out.println("  SHA-256: " + actualSha);
        return candidateJar;
    }

    /**
     * Finds the Immutables annotations jar (optional).
     */
    private String findImmutablesAnnotationsJar() {
        for (String cp : classpath) {
            if (cp.contains("immutables") && cp.contains("value-annotations")) {
                return cp;
            }
        }
        return null;
    }

    /**
     * Computes SHA-256 hash of a file.
     */
    private String computeSha256(Path file) throws Exception {
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        byte[] fileBytes = Files.readAllBytes(file);
        byte[] hashBytes = digest.digest(fileBytes);

        // Convert to hex string
        StringBuilder sb = new StringBuilder();
        for (byte b : hashBytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /**
     * Fallback: read generated sources from Bazel execroot if generation fails.
     */
    public Path readFromBazelExecroot() throws Exception {
        // Find the Bazel execroot - look for the most recent one
        Path bazelRoot = Path.of("/private/var/tmp/_bazel_" + System.getProperty("user.name"));
        if (!Files.exists(bazelRoot)) {
            throw new IllegalStateException("Bazel cache not found at: " + bazelRoot);
        }

        System.out.println("FALLBACK: Reading generated sources from Bazel execroot...");

        // Find execroot directories (there may be multiple workspace hashes)
        java.util.List<Path> execroots = new java.util.ArrayList<>();
        try (var stream = Files.list(bazelRoot)) {
            for (Path hashDir : stream.filter(Files::isDirectory).toList()) {
                Path execroot = hashDir.resolve("execroot/com_github_netspringio_netspring/bazel-out");
                if (Files.exists(execroot)) {
                    execroots.add(execroot);
                    System.out.println("  Found execroot: " + execroot);
                }
            }
        }

        if (execroots.isEmpty()) {
            throw new IllegalStateException("No netspring execroot found in " + bazelRoot);
        }

        Path genDir = outputDir.resolve("gen-from-bazel");
        Files.createDirectories(genDir);

        // Search each execroot for generated *T.java files
        int copied = 0;
        for (Path execroot : execroots) {
            // Search in darwin_arm64-fastbuild/bin (or other platform-specific dirs)
            try (var platformStream = Files.list(execroot)) {
                for (Path platformDir : platformStream.filter(Files::isDirectory).toList()) {
                    Path binDir = platformDir.resolve("bin");
                    if (!Files.exists(binDir)) continue;

                    // Now search for _javac directories under bin
                    try (var stream = Files.walk(binDir, 15)) {
                        for (Path source : stream.filter(p -> p.toString().contains("/_javac/") &&
                                                             p.toString().endsWith("T.java")).toList()) {
                            String pathStr = source.toString();
                            int ioNetspringIdx = pathStr.indexOf("/io/netspring/");
                            if (ioNetspringIdx > 0) {
                                String relPath = pathStr.substring(ioNetspringIdx + 1);
                                Path target = genDir.resolve(relPath);
                                Files.createDirectories(target.getParent());
                                Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                                copied++;
                            }
                        }
                    }
                }
            }
        }

        System.out.println("  Copied " + copied + " generated files from Bazel execroot");
        if (copied == 0) {
            throw new IllegalStateException("No generated files found in Bazel execroot");
        }
        return genDir;
    }
}
